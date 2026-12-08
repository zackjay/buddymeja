package com.msims.buddymeja;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Pembingkaian baris untuk Nordic UART.
 *
 * Desktop menghantar JSON UTF-8, satu objek setiap baris yang berakhir dengan '\n'.
 * Tulisan BLE boleh terpecah pada sempadan MTU (termasuk di tengah aksara
 * berbilang bait), jadi bait dikumpul dahulu dan hanya ditukar kepada teks
 * apabila baris lengkap.
 */
public final class LineFramer {

    /** Had saiz satu baris; baris lebih panjang dibuang (perlindungan memori). */
    public static final int MAX_LINE_BYTES = 64 * 1024;

    private final ByteArrayOutputStream buf = new ByteArrayOutputStream();
    private boolean overflow;

    /** Suap bait yang diterima; pulangkan baris lengkap (tanpa '\n' / '\r'). */
    public synchronized List<String> feed(byte[] data) {
        List<String> lines = new ArrayList<>();
        if (data == null) return lines;
        for (byte b : data) {
            if (b == '\n') {
                if (!overflow && buf.size() > 0) {
                    String line = new String(buf.toByteArray(), StandardCharsets.UTF_8).trim();
                    if (!line.isEmpty()) lines.add(line);
                }
                buf.reset();
                overflow = false;
            } else if (!overflow) {
                if (buf.size() >= MAX_LINE_BYTES) {
                    overflow = true;
                    buf.reset();
                } else {
                    buf.write(b);
                }
            }
        }
        return lines;
    }

    public synchronized void reset() {
        buf.reset();
        overflow = false;
    }

    /** Bait yang sedang menunggu '\n' (untuk ujian). */
    public synchronized int pendingBytes() {
        return buf.size();
    }

    /**
     * Pecah satu mesej kepada potongan untuk notify BLE. '\n' ditambah jika tiada.
     *
     * @param maxChunk saiz maksimum setiap potongan (MTU - 3), minimum 20
     */
    public static List<byte[]> chunk(String line, int maxChunk) {
        String withNl = line.endsWith("\n") ? line : line + "\n";
        byte[] all = withNl.getBytes(StandardCharsets.UTF_8);
        int size = Math.max(20, maxChunk);
        List<byte[]> out = new ArrayList<>();
        for (int i = 0; i < all.length; i += size) {
            int n = Math.min(size, all.length - i);
            byte[] part = new byte[n];
            System.arraycopy(all, i, part, 0, n);
            out.add(part);
        }
        return out;
    }
}
