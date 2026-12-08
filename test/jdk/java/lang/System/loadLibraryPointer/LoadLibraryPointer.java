/*
 * Copyright (c) 2026, Diktamen. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * This code is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 only, as
 * published by the Free Software Foundation.
 *
 * This code is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE.  See the GNU General Public License
 * version 2 for more details (a copy is included in the LICENSE file that
 * accompanied this code).
 *
 * In-house test for the in-house System::loadLibraryPointer, see
 * inhouse/loadlibrarypointer/README.md.
 */

/*
 * @test
 * @bug 00000000
 * @summary System.loadLibraryPointer maps a native library from an image in memory
 * @requires os.family == "windows"
 * @run main/othervm --enable-native-access=ALL-UNNAMED
 *      --sun-misc-unsafe-memory-access=allow LoadLibraryPointer
 */

import java.lang.reflect.Field;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;

public class LoadLibraryPointer {
    private static final String MODULE = "jli.dll";
    private static final String NAME = "inmemory-jli.dll";

    /**
     * Public so that the test can call it on an instance whose class comes from
     * another class loader: that loader's runtime package is not this one's.
     */
    public static class Helper {
        public void load(long pointer, String name) {
            System.loadLibraryPointer(pointer, name);
        }
    }

    public static void main(String[] args) throws Exception {
        Path file = Path.of(System.getProperty("java.home"), "bin", MODULE);
        byte[] image = Files.readAllBytes(file);
        long address = toNativeMemory(image);

        // Maps from memory under a name of the caller's choosing, with no file of that name anywhere
        System.loadLibraryPointer(address, NAME);

        // The same name from the same class loader is the same library: nothing to do
        System.loadLibraryPointer(address, NAME);

        // Another class loader may not load a name that is already loaded
        URL classes = Path.of(System.getProperty("test.classes")).toUri().toURL();
        try (URLClassLoader loader = new URLClassLoader(new URL[] { classes }, null)) {
            Class<?> helper = Class.forName("LoadLibraryPointer$Helper", true, loader);
            Object h = helper.getDeclaredConstructor().newInstance();
            try {
                helper.getMethod("load", long.class, String.class).invoke(h, address, NAME);
                throw new RuntimeException("expected UnsatisfiedLinkError");
            } catch (java.lang.reflect.InvocationTargetException e) {
                if (!(e.getCause() instanceof UnsatisfiedLinkError)) {
                    throw e;
                }
                System.out.println("other loader: " + e.getCause().getMessage());
            }
        }

        // An address that does not hold a library image fails, naming the library
        long bad = toNativeMemory(new byte[] { 1, 2, 3, 4 });
        try {
            System.loadLibraryPointer(bad, "not-a-library.dll");
            throw new RuntimeException("expected UnsatisfiedLinkError");
        } catch (UnsatisfiedLinkError expected) {
            if (!expected.getMessage().contains("not-a-library.dll")) {
                throw expected;
            }
            System.out.println("bad image: " + expected.getMessage());
        }

        try {
            System.loadLibraryPointer(0, NAME);
            throw new RuntimeException("expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) { }
        try {
            System.loadLibraryPointer(address, null);
            throw new RuntimeException("expected NullPointerException");
        } catch (NullPointerException expected) { }
    }

    /** The image in native memory, the way JNA prepares it. */
    private static long toNativeMemory(byte[] image) throws Exception {
        Field theUnsafe = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        sun.misc.Unsafe unsafe = (sun.misc.Unsafe) theUnsafe.get(null);
        long address = unsafe.allocateMemory(image.length);
        unsafe.copyMemory(image, sun.misc.Unsafe.ARRAY_BYTE_BASE_OFFSET, null, address, image.length);
        return address;
    }
}
