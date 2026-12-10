package dev.wristkit.wristlink;

import android.content.Context;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 迷你 DEX 类名扫描器（零依赖）。
 *
 * <p>HyperWatchLink 用 dexlib2 全量解析来找「持有 BtProxySleepCallback 字段的管理类」，
 * 腕刻为了控制体积不引那个依赖。这里只解析 DEX 的 class_defs → 类名，
 * 按名字粗筛候选后由调用方做结构契约校验——能扛住混淆改名，体积成本为零。</p>
 */
final class DexClassScanner {
    private static final String TAG = "FitDexScan";
    /** 单个 APK 里最多解析的 dex 数与类数上限，防御性截断。 */
    private static final int MAX_DEX = 16;
    private static final int MAX_CLASSES = 200_000;

    private DexClassScanner() {}

    /**
     * 列出宿主 APK（base + splits）里所有类的描述符名（已转成 {@code a.b.C} 形式）。
     * 解析失败的 dex 直接跳过；整个扫描失败返回空列表。
     */
    static List<String> listClassNames(Context context) {
        List<String> out = new ArrayList<>();
        try {
            String[] apks = context.getApplicationInfo().splitSourceDirs;
            List<String> paths = new ArrayList<>();
            if (context.getApplicationInfo().sourceDir != null) {
                paths.add(context.getApplicationInfo().sourceDir);
            }
            if (apks != null) {
                for (String p : apks) if (p != null) paths.add(p);
            }
            for (String path : paths) {
                scanApk(path, out);
            }
        } catch (Throwable error) {
            Log.w(TAG, "Class scan failed", error);
        }
        return out;
    }

    /** 名字符合关键词组合的候选（不区分大小写，全部关键词都要命中）。 */
    static List<String> filter(List<String> names, String... keywords) {
        List<String> out = new ArrayList<>();
        for (String name : names) {
            String lower = name.toLowerCase(java.util.Locale.ROOT);
            boolean hit = true;
            for (String keyword : keywords) {
                if (!lower.contains(keyword.toLowerCase(java.util.Locale.ROOT))) {
                    hit = false;
                    break;
                }
            }
            if (hit) out.add(name);
        }
        return out;
    }

    private static void scanApk(String path, List<String> out) {
        try (ZipFile zip = new ZipFile(path)) {
            int dexSeen = 0;
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements() && dexSeen < MAX_DEX) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.startsWith("classes") || !name.endsWith(".dex")) continue;
                dexSeen++;
                byte[] bytes = readEntry(zip, entry);
                if (bytes != null) parseDex(bytes, out);
            }
        } catch (IOException error) {
            Log.w(TAG, "APK scan failed for " + path, error);
        }
    }

    private static byte[] readEntry(ZipFile zip, ZipEntry entry) throws IOException {
        try (InputStream in = zip.getInputStream(entry)) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream((int) Math.min(entry.getSize(), 1 << 24));
            byte[] chunk = new byte[32 * 1024];
            int read;
            while ((read = in.read(chunk)) > 0) {
                buffer.write(chunk, 0, read);
                if (buffer.size() > 64 * 1024 * 1024) return null; // 异常 dex，放弃
            }
            return buffer.toByteArray();
        }
    }

    /** 解析 dex 的 class_defs，把类描述符（Lfoo/Bar;）转成 foo.Bar 加入 out。 */
    private static void parseDex(byte[] bytes, List<String> out) {
        if (bytes.length < 0x70) return;
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        if ((bytes[0] & 0xFF) != 'd' || (bytes[1] & 0xFF) != 'e' || (bytes[2] & 0xFF) != 'x') return;
        long stringIdsSize = uint(buf, 0x38);
        long stringIdsOff = uint(buf, 0x3c);
        long typeIdsSize = uint(buf, 0x40);
        long typeIdsOff = uint(buf, 0x44);
        long classDefsSize = uint(buf, 0x60);
        long classDefsOff = uint(buf, 0x64);
        if (stringIdsOff + stringIdsSize * 4 > bytes.length
                || typeIdsOff + typeIdsSize * 4 > bytes.length
                || classDefsOff + classDefsSize * 32 > bytes.length) return;
        int added = 0;
        for (int i = 0; i < classDefsSize && out.size() < MAX_CLASSES; i++, added++) {
            long classIdx = uint(buf, (int) (classDefsOff + i * 32));
            if (classIdx >= typeIdsSize) continue;
            long descIdx = uint(buf, (int) (typeIdsOff + classIdx * 4));
            String descriptor = stringAt(buf, bytes, (int) (stringIdsOff + descIdx * 4));
            if (descriptor == null || descriptor.length() < 3) continue;
            if (descriptor.charAt(0) == 'L' && descriptor.charAt(descriptor.length() - 1) == ';') {
                out.add(descriptor.substring(1, descriptor.length() - 1).replace('/', '.'));
            }
        }
    }

    private static String stringAt(ByteBuffer buf, byte[] bytes, int offsetRef) {
        long off = uint(buf, offsetRef);
        if (off < 0 || off >= bytes.length) return null;
        // uleb128:utf16_size 之后是 MUTF-8 字节，以 0 结尾。
        int p = (int) off;
        while (p < bytes.length && (bytes[p] & 0x80) != 0) p++; // 跳过 uleb128 首部
        p++;
        int start = p;
        while (p < bytes.length && bytes[p] != 0) p++;
        return new String(bytes, start, p - start, java.nio.charset.StandardCharsets.UTF_8);
    }

    private static long uint(ByteBuffer buf, int offset) {
        return buf.getInt(offset) & 0xFFFFFFFFL;
    }
}
