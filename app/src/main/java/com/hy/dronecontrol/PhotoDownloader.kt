package com.hy.dronecontrol

import android.util.Log
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPReply
import java.io.File
import java.io.FileOutputStream

class PhotoDownloader {
    companion object {
        private const val TAG = "PhotoDownloader"
        const val HOST = "192.168.100.1"
        const val USER = "HY819"
        const val PASS = "1663819"

        fun downloadLatest(remoteDir: String, localDir: File, lastPicName: String?): File? {
            val ftp = FTPClient()
            return try {
                ftp.connectTimeout = 5000
                ftp.connect(HOST, 21)
                if (!FTPReply.isPositiveCompletion(ftp.replyCode)) {
                    ftp.disconnect()
                    return null
                }
                if (!ftp.login(USER, PASS)) {
                    ftp.disconnect()
                    return null
                }
                ftp.enterLocalPassiveMode()
                ftp.setFileType(FTPClient.BINARY_FILE_TYPE)
                if (!ftp.changeWorkingDirectory(remoteDir)) {
                    ftp.disconnect()
                    return null
                }
                val files = ftp.listFiles() ?: emptyArray()
                var targetName: String? = null
                for (f in files) {
                    val name = f.name.lowercase()
                    if (name.endsWith(".jpg") || name.endsWith(".jpeg")) {
                        targetName = f.name
                    }
                }
                if (targetName == null) {
                    ftp.disconnect()
                    return null
                }
                if (lastPicName != null && lastPicName == targetName) {
                    ftp.disconnect()
                    return null
                }
                localDir.mkdirs()
                val localFile = File(localDir, targetName)
                val out = FileOutputStream(localFile)
                val ok = ftp.retrieveFile(targetName, out)
                out.close()
                ftp.disconnect()
                if (ok) localFile else null
            } catch (e: Exception) {
                Log.e(TAG, "download err: $e")
                try { ftp.disconnect() } catch (_: Exception) { }
                null
            }
        }
    }
}