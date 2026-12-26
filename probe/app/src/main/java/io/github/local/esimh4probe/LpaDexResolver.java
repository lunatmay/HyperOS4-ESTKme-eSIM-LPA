package io.github.local.esimh4probe;

import android.app.Dialog;
import android.content.Context;
import android.util.Log;
import dalvik.system.BaseDexClassLoader;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Pure-Java DEX bytecode & reflection resolver for MIUIEsimLPA (com.miui.euicc).
 *
 * <p>Uses a zero-overhead fast path for verified MIUIEsimLPA v4.1.0.1 / v5.1.2.1 signatures,
 * and falls back to scanning the loaded APK's classes*.dex by invariant log strings and method
 * signatures so future HyperOS LPA versions remain hookable without downgrading stock APKs.
 */
final class LpaDexResolver {
    private static final String TAG = "EsimH4Compat";

    final Method simUtilGetInstance;
    final Method simUtilGetPorts;
    final Method simUtilIsPortActive;
    final Method simUtilSyncNickname;
    final Method simUtilGetEidForSlot;

    final Method mepHelperIsMepMode;
    final Method deviceUtilHasMepFeature;
    final Method deviceUtilModemSupportsMep;

    final Method eidCacheSave;
    final Method eidDialogShowFromContext;
    final Method eidDialogShowWithEid;

    final Method lpaAppGetInstance;

    private LpaDexResolver(
            Method simUtilGetInstance,
            Method simUtilGetPorts,
            Method simUtilIsPortActive,
            Method simUtilSyncNickname,
            Method simUtilGetEidForSlot,
            Method mepHelperIsMepMode,
            Method deviceUtilHasMepFeature,
            Method deviceUtilModemSupportsMep,
            Method eidCacheSave,
            Method eidDialogShowFromContext,
            Method eidDialogShowWithEid,
            Method lpaAppGetInstance) {
        this.simUtilGetInstance = simUtilGetInstance;
        this.simUtilGetPorts = simUtilGetPorts;
        this.simUtilIsPortActive = simUtilIsPortActive;
        this.simUtilSyncNickname = simUtilSyncNickname;
        this.simUtilGetEidForSlot = simUtilGetEidForSlot;
        this.mepHelperIsMepMode = mepHelperIsMepMode;
        this.deviceUtilHasMepFeature = deviceUtilHasMepFeature;
        this.deviceUtilModemSupportsMep = deviceUtilModemSupportsMep;
        this.eidCacheSave = eidCacheSave;
        this.eidDialogShowFromContext = eidDialogShowFromContext;
        this.eidDialogShowWithEid = eidDialogShowWithEid;
        this.lpaAppGetInstance = lpaAppGetInstance;
    }

    static LpaDexResolver resolve(ClassLoader loader) throws Exception {
        Class<?> simUtilClass = loader.loadClass("com.miui.euicc.profileassistant.util.SimCardUtil");

        // 1. Fast path for verified 4.1.0.1 & 5.1.2.1 signatures
        Method mSimInst = tryMethod(simUtilClass, "h");
        Method mSimPorts = tryMethod(simUtilClass, "g", Context.class);
        Method mSimPortActive = tryMethod(simUtilClass, "t", Context.class, int.class);
        Method mSimSyncNick = tryMethod(simUtilClass, "y", String.class, String.class);
        Method mSimGetEid = tryMethod(simUtilClass, "e", Context.class, int.class);

        if (mSimInst == null || mSimInst.getReturnType() != simUtilClass) {
            mSimInst = findUniqueMethod(simUtilClass, true, simUtilClass);
        }
        if (mSimPorts == null || !List.class.isAssignableFrom(mSimPorts.getReturnType())) {
            mSimPorts = findUniqueMethod(simUtilClass, false, List.class, Context.class);
        }
        if (mSimPortActive == null || mSimPortActive.getReturnType() != boolean.class) {
            mSimPortActive = findUniqueMethod(simUtilClass, false, boolean.class, Context.class, int.class);
        }
        if (mSimSyncNick == null || mSimSyncNick.getReturnType() != boolean.class) {
            mSimSyncNick = findUniqueMethod(simUtilClass, false, boolean.class, String.class, String.class);
        }
        if (mSimGetEid == null || mSimGetEid.getReturnType() != String.class) {
            mSimGetEid = findUniqueMethod(simUtilClass, false, String.class, Context.class, int.class);
        }

        Method mMepMode = tryLoadedMethod(loader, "g4.a", "j", boolean.class, Context.class);
        Method mDevMepFeat = tryLoadedMethod(loader, "v3.b", "b", boolean.class);
        Method mDevModemMep = tryLoadedMethod(loader, "v3.b", "d", boolean.class);
        Method mSaveEid = tryLoadedMethod(loader, "q4.b", "q", void.class, String.class);
        Method mEidShowCtx = tryLoadedMethod(loader, "h3.n", "k", Dialog.class, Context.class);
        Method mEidShowStr = tryLoadedMethod(loader, "h3.n", "r", Dialog.class, Context.class, String.class);

        Method mLpaApp = null;
        try {
            Class<?> appClass = loader.loadClass("com.miui.euicc.LpaApplication");
            mLpaApp = tryMethod(appClass, "b");
            if (mLpaApp == null || mLpaApp.getReturnType() != appClass) {
                mLpaApp = findUniqueMethod(appClass, true, appClass);
            }
        } catch (Throwable ignored) {
        }

        // 2. Dynamic DEX bytecode fallback if any method shifted in a newer HyperOS LPA version
        boolean needsDexScan = mSimPorts == null || mSimPortActive == null || mSimGetEid == null
                || mMepMode == null || mDevMepFeat == null || mDevModemMep == null || mSaveEid == null;
        if (needsDexScan) {
            String apkPath = extractApkPath(loader);
            if (apkPath != null) {
                Log.i(TAG, "LpaDexResolver: scanning DEX for shifted signatures in " + apkPath);
                Map<String, DexHit> hits = scanApkByStrings(apkPath);
                if (mSimPorts == null) {
                    mSimPorts = loadHit(loader, hits.get("sim_ports"), List.class, Context.class);
                }
                if (mSimPortActive == null) {
                    mSimPortActive = loadHit(loader, hits.get("sim_port_active"), boolean.class, Context.class, int.class);
                }
                if (mSimGetEid == null) {
                    mSimGetEid = loadHit(loader, hits.get("sim_get_eid"), String.class, Context.class, int.class);
                }
                if (mMepMode == null) {
                    mMepMode = loadHit(loader, hits.get("mep_mode"), boolean.class, Context.class);
                }
                if (mDevMepFeat == null) {
                    mDevMepFeat = loadHit(loader, hits.get("dev_mep_feat"), boolean.class);
                }
                if (mDevModemMep == null) {
                    mDevModemMep = loadHit(loader, hits.get("dev_modem_mep"), boolean.class);
                }
                if (mSaveEid == null) {
                    mSaveEid = loadHit(loader, hits.get("save_eid"), void.class, String.class);
                }
            }
        }

        if (mSimInst == null || mSimPorts == null || mSimPortActive == null || mSimGetEid == null) {
            throw new NoSuchMethodException("Unable to resolve core SimCardUtil methods for MIUIEsimLPA");
        }
        mSimInst.setAccessible(true);
        mSimPorts.setAccessible(true);
        mSimPortActive.setAccessible(true);
        mSimGetEid.setAccessible(true);
        if (mSimSyncNick != null) mSimSyncNick.setAccessible(true);
        if (mSaveEid != null) mSaveEid.setAccessible(true);
        if (mEidShowStr != null) mEidShowStr.setAccessible(true);
        if (mLpaApp != null) mLpaApp.setAccessible(true);

        return new LpaDexResolver(
                mSimInst,
                mSimPorts,
                mSimPortActive,
                mSimSyncNick,
                mSimGetEid,
                mMepMode,
                mDevMepFeat,
                mDevModemMep,
                mSaveEid,
                mEidShowCtx,
                mEidShowStr,
                mLpaApp);
    }

    private static Method tryMethod(Class<?> cls, String name, Class<?>... params) {
        try {
            return cls.getDeclaredMethod(name, params);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Method tryLoadedMethod(
            ClassLoader loader, String className, String methodName, Class<?> expectedRet, Class<?>... params) {
        try {
            Class<?> cls = loader.loadClass(className);
            Method m = cls.getDeclaredMethod(methodName, params);
            if (expectedRet == null || expectedRet.isAssignableFrom(m.getReturnType())) {
                return m;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Method findUniqueMethod(
            Class<?> cls, boolean expectStatic, Class<?> retType, Class<?>... params) {
        Method found = null;
        for (Method m : cls.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers()) != expectStatic) continue;
            if (!retType.isAssignableFrom(m.getReturnType())) continue;
            Class<?>[] pt = m.getParameterTypes();
            if (pt.length != params.length) continue;
            boolean ok = true;
            for (int i = 0; i < pt.length; i++) {
                if (pt[i] != params[i]) {
                    ok = false;
                    break;
                }
            }
            if (ok) {
                if (found != null) return null; // ambiguous
                found = m;
            }
        }
        return found;
    }

    private static Method loadHit(ClassLoader loader, DexHit hit, Class<?> retType, Class<?>... params) {
        if (hit == null) return null;
        return tryLoadedMethod(loader, hit.className, hit.methodName, retType, params);
    }

    private static String extractApkPath(ClassLoader loader) {
        if (loader instanceof BaseDexClassLoader) {
            String desc = loader.toString();
            int idx = desc.indexOf("dex file \"");
            if (idx >= 0) {
                int start = idx + 10;
                int end = desc.indexOf('"', start);
                if (end > start) {
                    String path = desc.substring(start, end);
                    int bang = path.indexOf('!');
                    return bang > 0 ? path.substring(0, bang) : path;
                }
            }
            int zidx = desc.indexOf("zip file \"");
            if (zidx >= 0) {
                int start = zidx + 10;
                int end = desc.indexOf('"', start);
                if (end > start) {
                    return desc.substring(start, end);
                }
            }
        }
        return null;
    }

    private static final class DexHit {
        final String className;
        final String methodName;

        DexHit(String className, String methodName) {
            this.className = className;
            this.methodName = methodName;
        }
    }

    private static Map<String, DexHit> scanApkByStrings(String apkPath) {
        Map<String, DexHit> hits = new HashMap<>();
        try (ZipFile zip = new ZipFile(apkPath)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.startsWith("classes") || !name.endsWith(".dex")) continue;
                try (InputStream in = zip.getInputStream(entry)) {
                    byte[] dexBytes = in.readAllBytes();
                    scanSingleDex(dexBytes, hits);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "LpaDexResolver DEX scan failed: " + t.getClass().getSimpleName());
        }
        return hits;
    }

    private static void scanSingleDex(byte[] data, Map<String, DexHit> hits) {
        if (data.length < 112) return;
        ByteBuffer bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int stringIdsSize = bb.getInt(56);
        int stringIdsOff = bb.getInt(60);
        int typeIdsSize = bb.getInt(64);
        int typeIdsOff = bb.getInt(68);
        int methodIdsSize = bb.getInt(88);
        int methodIdsOff = bb.getInt(92);
        int classDefsSize = bb.getInt(96);
        int classDefsOff = bb.getInt(100);

        String[] strings = new String[stringIdsSize];
        Map<Integer, String> anchorIdxToKey = new HashMap<>();
        for (int i = 0; i < stringIdsSize; i++) {
            int off = bb.getInt(stringIdsOff + i * 4);
            int p = skipUleb128(data, off);
            int end = p;
            while (end < data.length && data[end] != 0) end++;
            String s = new String(data, p, end - p, StandardCharsets.UTF_8);
            strings[i] = s;
            if (s.contains("getEsimPortList")) {
                anchorIdxToKey.put(i, "sim_ports");
            } else if ("Esim port ".equals(s)) {
                anchorIdxToKey.put(i, "sim_port_active");
            } else if (s.startsWith("get EID for slot ")) {
                anchorIdxToKey.put(i, "sim_get_eid");
            } else if (s.contains("isDeviceInMEPMode:")) {
                anchorIdxToKey.put(i, "mep_mode");
            } else if ("android.hardware.telephony.euicc.mep".equals(s)) {
                anchorIdxToKey.put(i, "dev_mep_feat");
            } else if (s.startsWith("Modem supports MEP:")) {
                anchorIdxToKey.put(i, "dev_modem_mep");
            } else if ("euicc_eid_data".equals(s)) {
                anchorIdxToKey.put(i, "save_eid");
            }
        }
        if (anchorIdxToKey.isEmpty()) return;

        String[] types = new String[typeIdsSize];
        for (int i = 0; i < typeIdsSize; i++) {
            int didx = bb.getInt(typeIdsOff + i * 4);
            types[i] = (didx >= 0 && didx < strings.length) ? strings[didx] : "";
        }

        for (int i = 0; i < classDefsSize; i++) {
            int base = classDefsOff + i * 32;
            int classIdx = bb.getInt(base);
            int classDataOff = bb.getInt(base + 24);
            if (classDataOff == 0 || classIdx < 0 || classIdx >= types.length) continue;
            String desc = types[classIdx];
            if (!desc.startsWith("L") || !desc.endsWith(";")) continue;
            String javaClassName = desc.substring(1, desc.length() - 1).replace('/', '.');

            int[] pos = new int[]{classDataOff};
            int sfCnt = readUleb128(data, pos);
            int ifCnt = readUleb128(data, pos);
            int dmCnt = readUleb128(data, pos);
            int vmCnt = readUleb128(data, pos);
            for (int f = 0; f < sfCnt + ifCnt; f++) {
                readUleb128(data, pos);
                readUleb128(data, pos);
            }
            for (int pass = 0; pass < 2; pass++) {
                int mCnt = (pass == 0) ? dmCnt : vmCnt;
                int midx = 0;
                for (int m = 0; m < mCnt; m++) {
                    midx += readUleb128(data, pos);
                    readUleb128(data, pos); // access
                    int codeOff = readUleb128(data, pos);
                    if (codeOff == 0 || midx < 0 || midx >= methodIdsSize) continue;
                    int nameIdx = bb.getInt(methodIdsOff + midx * 8 + 4);
                    if (nameIdx < 0 || nameIdx >= strings.length) continue;
                    String mName = strings[nameIdx];
                    scanCodeForAnchors(bb, codeOff, anchorIdxToKey, javaClassName, mName, hits);
                }
            }
        }
    }

    private static void scanCodeForAnchors(
            ByteBuffer bb,
            int codeOff,
            Map<Integer, String> anchors,
            String className,
            String methodName,
            Map<String, DexHit> hits) {
        int insnsSize = bb.getInt(codeOff + 12);
        int insnsBase = codeOff + 16;
        int i = 0;
        while (i < insnsSize) {
            int word = bb.getShort(insnsBase + i * 2) & 0xFFFF;
            int op = word & 0xFF;
            if (op == 0x1A && i + 1 < insnsSize) {
                int sidx = bb.getShort(insnsBase + (i + 1) * 2) & 0xFFFF;
                String key = anchors.get(sidx);
                if (key != null && !hits.containsKey(key)) {
                    if (!"dev_mep_feat".equals(key) || !className.startsWith("com.miui.euicc.profileassistant")) {
                        hits.put(key, new DexHit(className, methodName));
                    }
                }
                i += 2;
            } else if (op == 0x1B && i + 2 < insnsSize) {
                int lo = bb.getShort(insnsBase + (i + 1) * 2) & 0xFFFF;
                int hi = bb.getShort(insnsBase + (i + 2) * 2) & 0xFFFF;
                String key = anchors.get(lo | (hi << 16));
                if (key != null && !hits.containsKey(key)) {
                    hits.put(key, new DexHit(className, methodName));
                }
                i += 3;
            } else {
                i += opcodeWidth(bb, insnsBase, i, word, op);
            }
        }
    }

    private static int opcodeWidth(ByteBuffer bb, int base, int i, int word, int op) {
        if (op == 0x00) {
            if (word == 0x0100) {
                int sz = bb.getShort(base + (i + 1) * 2) & 0xFFFF;
                return sz * 2 + 4;
            }
            if (word == 0x0200) {
                int sz = bb.getShort(base + (i + 1) * 2) & 0xFFFF;
                return sz * 4 + 2;
            }
            if (word == 0x0300) {
                int ew = bb.getShort(base + (i + 1) * 2) & 0xFFFF;
                int sz = bb.getInt(base + (i + 2) * 2);
                return (sz * ew + 1) / 2 + 4;
            }
            return 1;
        }
        if (op == 0x18) return 5;
        if ((op >= 0x6E && op <= 0x72) || (op >= 0x74 && op <= 0x78)
                || op == 0x03 || op == 0x06 || op == 0x09 || op == 0x14 || op == 0x17
                || op == 0x1B || (op >= 0x24 && op <= 0x26) || (op >= 0x2A && op <= 0x2C)
                || op >= 0xFA) {
            return 3;
        }
        if (op == 0x02 || op == 0x05 || op == 0x08 || op == 0x13 || op == 0x15 || op == 0x16
                || op == 0x19 || op == 0x1A || op == 0x1C || op == 0x1F || op == 0x20
                || op == 0x22 || op == 0x23 || op == 0x29 || (op >= 0x2D && op <= 0x3D)
                || (op >= 0x44 && op <= 0x6D) || (op >= 0x90 && op <= 0xAF) || (op >= 0xD0 && op <= 0xE2)) {
            return 2;
        }
        return 1;
    }

    private static int readUleb128(byte[] data, int[] pos) {
        int result = 0;
        int shift = 0;
        while (true) {
            int b = data[pos[0]++] & 0xFF;
            result |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) break;
            shift += 7;
        }
        return result;
    }

    private static int skipUleb128(byte[] data, int p) {
        while ((data[p++] & 0x80) != 0) {
            // advance
        }
        return p;
    }
}
