package org.libsdl.app

class SDLActivity {
    external fun nativeGetFlySendData2(info: FlySendInfo, n: Int): ByteArray?

    companion object {
        init {
            try {
                System.loadLibrary("main")
            } catch (_: Throwable) {
            }
        }
    }
}
EOF