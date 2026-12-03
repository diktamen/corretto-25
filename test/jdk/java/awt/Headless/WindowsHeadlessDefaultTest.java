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
 * You should have received a copy of the GNU General Public License version
 * 2 along with this work; if not, write to the Free Software Foundation,
 * Inc., 51 Franklin St, Fifth Floor, Boston, MA 02110-1301 USA.
 */

/*
 * @test
 * @summary On Windows, keep the JDK 21 behaviour: java.awt.headless defaults
 *          to false even in a session without desktop access (a service, an
 *          SSH session), and a JFrame can be created and shown there.
 *          -Djava.awt.headless=true still makes AWT headless.
 * @requires os.family == "windows"
 * @library /test/lib
 * @run main/othervm/timeout=300 WindowsHeadlessDefaultTest
 */

import java.awt.Frame;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.HeadlessException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;

import jdk.test.lib.process.OutputAnalyzer;
import jdk.test.lib.process.ProcessTools;

public class WindowsHeadlessDefaultTest {

    public static void main(String[] args) throws Exception {
        // Informational: only a process in Session 0 (a service, an SSH
        // session) has no desktop access and exercises the case this test
        // guards. In an interactive session the headful cases pass with or
        // without the fix.
        System.out.println("Windows session (name, id) = " + windowsSession());

        // Each case runs in a fresh JVM: the headless decision is made once
        // per JVM and AWT cannot be re-initialised.
        runCase("headless", "-Djava.awt.headless=true");
        runCase("headful", "-Djava.awt.headless=false");
        runCase("headful");  // no property: the default must be headful
    }

    private static void runCase(String mode, String... jvmArgs) throws Exception {
        List<String> cmd = new ArrayList<>(List.of(jvmArgs));
        cmd.add(Child.class.getName());
        cmd.add(mode);
        System.out.println("=== " + mode + " " + String.join(" ", jvmArgs));
        OutputAnalyzer out = ProcessTools.executeProcess(
                ProcessTools.createTestJavaProcessBuilder(cmd));
        System.out.println(out.getOutput());
        out.shouldHaveExitValue(0);
        out.shouldContain("CHILD PASSED");
    }

    public static class Child {

        public static void main(String[] args) throws Exception {
            String mode = args[0];
            System.out.println("java.awt.headless property = "
                    + System.getProperty("java.awt.headless"));

            boolean headless = GraphicsEnvironment.isHeadless();
            System.out.println("isHeadless() = " + headless);

            switch (mode) {
                case "headless" -> expectHeadless(headless);
                case "headful" -> expectHeadful(headless);
                default -> throw new IllegalArgumentException(mode);
            }
            System.out.println("CHILD PASSED");
            System.exit(0);
        }

        private static void expectHeadless(boolean headless) {
            if (!headless) {
                throw new RuntimeException("isHeadless() must be true");
            }
            try {
                new Frame("WindowsHeadlessDefaultTest");
                throw new RuntimeException("new Frame() must throw HeadlessException");
            } catch (HeadlessException expected) {
                System.out.println("got expected " + expected.getClass().getName());
            }
        }

        private static void expectHeadful(boolean headless) throws Exception {
            if (headless) {
                throw new RuntimeException("isHeadless() must be false");
            }
            GraphicsDevice[] screens =
                    GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices();
            System.out.println("screen devices = " + screens.length);
            if (screens.length == 0) {
                throw new RuntimeException("no screen devices");
            }

            AtomicReference<Throwable> edtFailure = new AtomicReference<>();
            Thread.setDefaultUncaughtExceptionHandler(
                    (t, e) -> edtFailure.compareAndSet(null, e));
            JFrame[] frame = new JFrame[1];
            SwingUtilities.invokeAndWait(() -> {
                frame[0] = new JFrame("WindowsHeadlessDefaultTest");
                frame[0].setSize(200, 100);
                frame[0].setVisible(true);
            });
            SwingUtilities.invokeAndWait(() -> frame[0].dispose());
            SwingUtilities.invokeAndWait(() -> { });
            if (edtFailure.get() != null) {
                throw new RuntimeException("exception on the EDT", edtFailure.get());
            }
            System.out.println("JFrame shown and disposed");
        }
    }

    // Session name and id of this process, e.g. "Services","0" or "Console","1".
    private static String windowsSession() {
        try {
            Process p = new ProcessBuilder("tasklist", "/FI",
                    "PID eq " + ProcessHandle.current().pid(), "/FO", "CSV", "/NH")
                    .redirectErrorStream(true).start();
            String line = new String(p.getInputStream().readAllBytes()).trim();
            p.waitFor();
            String[] fields = line.split("\",\"");
            return fields.length >= 4 ? fields[2] + ", " + fields[3] : "unknown (" + line + ")";
        } catch (Exception e) {
            return "unknown (" + e + ")";
        }
    }
}
