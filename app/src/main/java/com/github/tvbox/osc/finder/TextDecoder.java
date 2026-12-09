package com.github.tvbox.osc.finder;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;

/**
 * 配置正文编码回退，对齐桌面 {@code source_probe.py:231-251 _decode_body()}。
 *
 * <p>国内大量苹果CMS / 直播源返回 GBK 甚至 GB2312，直接按 UTF-8 解会得到
 * 一串替换字符，随后 JSON 解析失败，看起来像"源挂了"。顺序为
 * {@code utf-8 → gbk → ISO-8859-1}，后者只作兜底保证不抛异常。
 *
 * <p>严格用 {@link CharsetDecoder} + REPORT，不能用 {@code new String(bytes, "UTF-8")}：
 * 后者遇到非法字节会静默替换，导致探测不出编码错误。
 */
public final class TextDecoder {

    private TextDecoder() {
    }

    public static String decode(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return "";
        }
        // 去 UTF-8 BOM
        int off = 0;
        if (bytes.length >= 3 && (bytes[0] & 0xff) == 0xef
                && (bytes[1] & 0xff) == 0xbb && (bytes[2] & 0xff) == 0xbf) {
            off = 3;
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes, off, bytes.length - off);
        String utf8 = tryDecode(buf.duplicate(), Charset.forName("UTF-8"));
        if (utf8 != null) {
            return utf8;
        }
        String gbk = tryDecode(buf.duplicate(), Charset.forName("GBK"));
        if (gbk != null) {
            return gbk;
        }
        return new String(bytes, off, bytes.length - off, Charset.forName("ISO-8859-1"));
    }

    private static String tryDecode(ByteBuffer buf, Charset charset) {
        CharsetDecoder decoder = charset.newDecoder();
        decoder.onMalformedInput(CodingErrorAction.REPORT);
        decoder.onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            CharBuffer out = decoder.decode(buf);
            return out.toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }
}
