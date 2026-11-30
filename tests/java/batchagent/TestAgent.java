package batchagent;

import java.lang.instrument.Instrumentation;

/** Hands the test its Instrumentation (run with -javaagent:<jar of this class>). */
public final class TestAgent {
    public static volatile Instrumentation inst;

    public static void premain(String args, Instrumentation i) {
        inst = i;
        // -Dpzremedy.test.preload=a.B,c.D loads classes before the next agent runs, as
        // ZombieBuddy's own start-up does with some game classes
        String preload = System.getProperty("pzremedy.test.preload");
        if (preload != null) {
            for (String n : preload.split(",")) {
                try {
                    Class.forName(n, false, ClassLoader.getSystemClassLoader());
                } catch (ClassNotFoundException e) {
                    System.out.println("preload: no " + n);
                }
            }
        }
    }
}
