package com.hy.dronecontrol

import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPFile
import org.apache.commons.net.ftp.FTPReply
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Locale

class PhotoDownloader {
    data class RemotePhoto(
        val dir: String,
        val name: String,
        val size: Long,
        val timeMs: Long
    )

    data class DownloadedPhoto(
        val file: File,
        val remoteName: String,
        val remoteDir: String,
        val timeMs: Long
    )

    companion object {
        private const val TAG = "PhotoDownloader"
        const val HOST = "192.168.100.1"
        const val USER = "HY819"
        const val PASS = "1663819"

        // Nome das fotos do HfunPro: 20261215_100949_517.jpg
        private val NAME_RE = Regex("(\\d{8})_(\\d{6})(?:_(\\d{1,3}))?")

        // Tenta interpretar data/hora local embutida no nome do arquivo.
        fun parseNameTime(name: String): Long {
            val m = NAME_RE.find(name) ?: return 0L
            return try {
                val base = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).parse(m.groupValues[1] + "_" + m.groupValues[2])
                val ms = m.groupValues.getOrNull(3)?.takeIf { it.isNotEmpty() }?.padStart(3, '0')?.toIntOrNull() ?: 0
                (base?.time ?: return 0L) + ms
            } catch (_: Exception) {
                0L
            }
        }

        private fun photoTime(f: FTPFile): Long {
            val ftpTime = try {
                val t = f.timestamp?.timeInMillis ?: 0L
                if (t > 946684800000L) t else 0L // depois de 2000-01-01
            } catch (_: Exception) {
                0L
            }
            val nameTime = parseNameTime(f.name)
            // O nome usa o relogio do drone (alinhado ao celular); o MDTM do
            // servidor pode nao existir. Prefere o nome quando disponivel.
            return when {
                nameTime > 0L -> nameTime
                else -> ftpTime
            }
        }

        private fun listPhotos(ftp: FTPClient, remoteDir: String): List<RemotePhoto> {
            val files = ftp.listFiles(remoteDir) ?: return emptyList()
            val out = ArrayList<RemotePhoto>()
            for (f in files) {
                if (f == null || f.isDirectory) continue
                val name = f.name ?: continue
                val lower = name.lowercase(Locale.US)
                if (!lower.endsWith(".jpg") && !lower.endsWith(".jpeg")) continue
                out.add(RemotePhoto(remoteDir, name, f.size, photoTime(f)))
            }
            return out
        }

        private fun uniqueLocalFile(localDir: File, remoteName: String): File {
            var dest = File(localDir, remoteName)
            if (!dest.exists()) return dest
            val base = remoteName.substringBeforeLast('.')
            val ext = remoteName.substringAfterLast('.', "jpg")
            var n = 1
            while (true) {
                dest = File(localDir, "${base}_$n.$ext")
                if (!dest.exists()) return dest
                n++
            }
        }

        // Tenta achar a foto nova mais recente nos diretorios remotos e baixar.
        // So considera fotos que nao estao em excludeNames e cujo horario seja
        // >= minTimeMs (tolerancia de 2 s). Retorna null se nao houver ou em
        // erro de rede (tenta de novo no proximo poll).
        private fun tryFindAndDownload(
            remoteDirs: List<String>,
            localDir: File,
            minTimeMs: Long,
            excludeNames: Set<String>
        ): DownloadedPhoto? {
            val ftp = FTPClient()
            return try {
                ftp.connectTimeout = 4000
                ftp.defaultTimeout = 5000
                ftp.connect(HOST, 21)
                if (!FTPReply.isPositiveCompletion(ftp.replyCode)) {
                    Logger.logLimited("ftp-connect", TAG, "conexao FTP recusada: ${ftp.replyCode} ${ftp.replyString}", 5000L)
                    try { ftp.disconnect() } catch (_: Exception) { }
                    return null
                }
                if (!ftp.login(USER, PASS)) {
                    Logger.error(TAG, "login FTP falhou: ${ftp.replyCode} ${ftp.replyString}")
                    try { ftp.disconnect() } catch (_: Exception) { }
                    return null
                }
                ftp.enterLocalPassiveMode()
                ftp.setFileType(FTPClient.BINARY_FILE_TYPE)
                try { ftp.setDataTimeout(10000) } catch (_: Throwable) { }

                var best: RemotePhoto? = null
                for (dir in remoteDirs) {
                    val photos = try {
                        listPhotos(ftp, dir)
                    } catch (e: Exception) {
                        Logger.logLimited("ftp-list-$dir", "FTP", "list $dir err: $e", 5000L)
                        emptyList()
                    }
                    for (p in photos) {
                        if (p.name in excludeNames) continue
                        if (p.size <= 0L) continue
                        if (minTimeMs > 0L && p.timeMs > 0L && p.timeMs < minTimeMs - 2000L) continue
                        val b = best
                        if (b == null || p.timeMs > b.timeMs || (p.timeMs == b.timeMs && p.name > b.name)) {
                            best = p
                        }
                    }
                }
                val photo = best
                if (photo == null) {
                    try { ftp.disconnect() } catch (_: Exception) { }
                    return null
                }

                localDir.mkdirs()
                val fullRemote = photo.dir.trimEnd('/') + "/" + photo.name
                Logger.log(TAG, "baixando ${photo.name} (${photo.size} bytes) de ${photo.dir}")
                val tmp = File(localDir, photo.name + ".part")
                if (tmp.exists()) tmp.delete()
                val out = FileOutputStream(tmp)
                val ok = try {
                    ftp.retrieveFile(fullRemote, out)
                } finally {
                    try { out.close() } catch (_: Exception) { }
                }
                try { ftp.disconnect() } catch (_: Exception) { }
                if (!ok) {
                    tmp.delete()
                    Logger.error(TAG, "falha ao baixar ${photo.name} (${photo.dir})")
                    return null
                }
                if (photo.size > 0L && tmp.length() != photo.size) {
                    Logger.error(TAG, "tamanho diferente para ${photo.name}: ${tmp.length()} != ${photo.size}")
                    tmp.delete()
                    return null
                }
                val dest = uniqueLocalFile(localDir, photo.name)
                if (!tmp.renameTo(dest)) {
                    Logger.error(TAG, "falha ao renomear ${tmp.name} -> ${dest.name}")
                    tmp.delete()
                    return null
                }
                Logger.log(TAG, "foto baixada ${photo.name} (${dest.length()} bytes) de ${photo.dir}")
                DownloadedPhoto(dest, photo.name, photo.dir, photo.timeMs)
            } catch (e: Exception) {
                Logger.logLimited("ftp-err", TAG, "download err: $e", 3000L)
                try { ftp.disconnect() } catch (_: Exception) { }
                null
            }
        }

        // Fica consultando o FTP ate aparecer uma foto nova (posterior ao
        // clique) e baixa essa foto. Evita baixar foto antiga e evita esperar
        // um tempo fixo: retorna assim que a foto nova aparece.
        fun waitForNewPhoto(
            remoteDirs: List<String>,
            localDir: File,
            minTimeMs: Long,
            excludeNames: Set<String>,
            timeoutMs: Long = 15000L,
            pollMs: Long = 1000L,
            onWait: ((elapsedMs: Long) -> Unit)? = null
        ): DownloadedPhoto? {
            val start = System.currentTimeMillis()
            val deadline = start + timeoutMs
            while (true) {
                val found = tryFindAndDownload(remoteDirs, localDir, minTimeMs, excludeNames)
                if (found != null) return found
                val now = System.currentTimeMillis()
                if (now >= deadline) {
                    Logger.warn(TAG, "timeout aguardando foto nova (${timeoutMs} ms) em $remoteDirs")
                    return null
                }
                onWait?.invoke(now - start)
                val left = deadline - now
                try {
                    Thread.sleep(minOf(pollMs, left).coerceAtLeast(1L))
                } catch (_: InterruptedException) {
                    return null
                }
            }
        }
    }
}
