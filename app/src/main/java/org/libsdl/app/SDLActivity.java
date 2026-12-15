package org.libsdl.app;

// Declaracoes JNI com as mesmas assinaturas estaticas usadas pelo app
// original (classes2.dex -> SDLActivity). A serializacao fica na libmain.so.
public final class SDLActivity {
    static {
        try {
            System.loadLibrary("main");
        } catch (Throwable ignored) {
        }
    }

    private SDLActivity() {
    }

    // [magic=0x68, tipo=0x01, len=0x0D, 13 bytes de payload, checksum]
    // gravado em info.dataA9 (17 bytes). flag=true usa o layout A9 normal
    // (GoHome no bit 53 = byte 6 bit 5); flag=false usa o layout antigo.
    public static native void nativeGetFlySendDataA9(FlySendInfo info, int n, boolean flag);

    // Mesmo empacotamento usado pelo FlySendRunnable original: passa
    // info.getLength() (13) como segundo argumento.
    public static void getFlySendDataA9(FlySendInfo info, boolean flag) {
        nativeGetFlySendDataA9(info, info.getLength(), flag);
    }
}
