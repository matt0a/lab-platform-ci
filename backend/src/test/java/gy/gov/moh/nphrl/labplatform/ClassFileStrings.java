package gy.gov.moh.nphrl.labplatform;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The string literals a compiled class holds: every {@code CONSTANT_Utf8} entry of its constant pool that a
 * {@code CONSTANT_String} entry points at (plan 5c (l), K5, the table-access rule of S5.3). A Java string literal, a
 * text block, a compile-time constant another class's constant was inlined from, and the recipe of a string
 * concatenation ({@code "DELETE FROM " + table}, held as a {@code CONSTANT_String} bootstrap argument) are all such
 * entries. The names of classes, fields and methods are {@code CONSTANT_Utf8} entries too, but no {@code CONSTANT_String}
 * points at them, so an enum constant named {@code IMPORT_BATCH} used through {@code getstatic} is not a literal.
 *
 * <p><b>Stated limits.</b> A string built at run time from pieces that are each no table name, and a string held only
 * in an annotation's value (an annotation element is a {@code CONSTANT_Utf8} entry no {@code CONSTANT_String} points
 * at), are not seen.
 *
 * <p>The format is the Java Virtual Machine Specification's, section 4.4 (Java SE 21): a constant pool entry's tag decides
 * its length; {@code Long} and {@code Double} take two slots.
 */
public final class ClassFileStrings {

    private ClassFileStrings() {}

    /** The string literals of the class file {@code bytes}, in constant pool order. */
    public static List<String> literals(byte[] bytes) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (in.readInt() != 0xCAFEBABE) {
                throw new IllegalArgumentException("not a class file");
            }
            in.readUnsignedShort(); // minor version
            in.readUnsignedShort(); // major version
            int count = in.readUnsignedShort();
            String[] utf8 = new String[count];
            List<Integer> stringTargets = new ArrayList<>();
            for (int index = 1; index < count; index++) {
                int tag = in.readUnsignedByte();
                switch (tag) {
                    case 1 -> utf8[index] = in.readUTF(); // CONSTANT_Utf8 (modified UTF-8, as readUTF reads it)
                    case 3, 4 -> in.skipNBytes(4); // Integer, Float
                    case 5, 6 -> { // Long, Double: two slots
                        in.skipNBytes(8);
                        index++;
                    }
                    case 7, 16, 19, 20 -> in.skipNBytes(2); // Class, MethodType, Module, Package
                    case 8 -> stringTargets.add(in.readUnsignedShort()); // String
                    case 9, 10, 11, 12, 17, 18 -> in.skipNBytes(4); // refs, NameAndType, Dynamic, InvokeDynamic
                    case 15 -> in.skipNBytes(3); // MethodHandle
                    default -> throw new IllegalArgumentException("unknown constant pool tag " + tag);
                }
            }
            List<String> literals = new ArrayList<>();
            Set<Integer> seen = new HashSet<>();
            for (int target : stringTargets) {
                if (seen.add(target)) {
                    literals.add(utf8[target]);
                }
            }
            return literals;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The string literals of the loaded class {@code type}, read from its class file on the class path. */
    public static List<String> literals(Class<?> type) {
        String resource = "/" + type.getName().replace('.', '/') + ".class";
        try (InputStream in = type.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("no class file for " + type.getName());
            }
            return literals(in.readAllBytes());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
