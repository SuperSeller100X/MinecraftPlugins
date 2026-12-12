package dev.superseller.veltryx.christmas;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Maps the biome-only packet's 26.2/26.3 quart-cell containers to snowy plains,
 * leaving vanilla desert cells unchanged. Never mutates its input or a world.
 */
public final class SnowBiomeCodec {
    private SnowBiomeCodec() { }
    public static byte[] overlay(byte[] data, int globalBits, int registrySize, int snowy, int desert) {
        if (data == null || data.length == 0 || data.length > 2_097_152 || globalBits < 4 || globalBits > 31
                || registrySize <= 0 || snowy < 0 || snowy >= registrySize || desert < 0 || desert >= registrySize || snowy == desert)
            throw new IllegalArgumentException("Invalid biome packet parameters");
        try {
            ByteBuffer in = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN);
            ByteArrayOutputStream out = new ByteArrayOutputStream(data.length);
            int sections = 0;
            while (in.hasRemaining()) {
                if (++sections > 256) throw new IllegalArgumentException("Too many biome sections");
                int bits = Byte.toUnsignedInt(in.get());
                if (bits == 0) {
                    int single = readVarInt(in); validateId(single, registrySize);
                    out.write(0); writeVarInt(out, single == desert ? desert : snowy);
                    continue;
                }
                int[] palette = null;
                if (bits <= 3) {
                    int count = readVarInt(in);
                    if (count < 1 || count > (1 << bits)) throw new IllegalArgumentException("Invalid biome palette");
                    palette = new int[count];
                    for (int i = 0; i < count; i++) { palette[i] = readVarInt(in); validateId(palette[i], registrySize); }
                } else if (bits != globalBits) throw new IllegalArgumentException("Unexpected direct biome width");
                int perWord = 64 / bits;
                int words = (64 + perWord - 1) / perWord;
                long[] packed = new long[words];
                for (int i = 0; i < words; i++) packed[i] = in.getLong();
                long mask = (1L << bits) - 1, desertCells = 0L;
                for (int i = 0; i < 64; i++) {
                    int value = (int) ((packed[i / perWord] >>> ((i % perWord) * bits)) & mask);
                    if (palette != null) {
                        if (value >= palette.length) throw new IllegalArgumentException("Invalid biome palette index");
                        value = palette[value];
                    }
                    validateId(value, registrySize);
                    if (value == desert) desertCells |= 1L << i;
                }
                if (desertCells == 0L || desertCells == -1L) {
                    out.write(0); writeVarInt(out, desertCells == 0L ? snowy : desert);
                } else {
                    out.write(1); writeVarInt(out, 2); writeVarInt(out, snowy); writeVarInt(out, desert);
                    for (int shift = 56; shift >= 0; shift -= 8) out.write((int) (desertCells >>> shift) & 0xff);
                }
            }
            return out.toByteArray();
        } catch (java.nio.BufferUnderflowException ex) { throw new IllegalArgumentException("Truncated biome packet", ex); }
    }
    private static void validateId(int id, int size) {
        if (id < 0 || id >= size) throw new IllegalArgumentException("Unknown biome id");
    }
    private static int readVarInt(ByteBuffer in) {
        int value = 0;
        for (int shift = 0; shift < 35; shift += 7) {
            int next = Byte.toUnsignedInt(in.get());
            if (shift == 28 && (next & 0xf0) != 0) throw new IllegalArgumentException("Oversized VarInt");
            value |= (next & 0x7f) << shift;
            if ((next & 0x80) == 0) return value;
        }
        throw new IllegalArgumentException("Oversized VarInt");
    }
    private static void writeVarInt(ByteArrayOutputStream out, int value) {
        do { int next = value & 0x7f; value >>>= 7; out.write(value == 0 ? next : next | 0x80); } while (value != 0);
    }
}
