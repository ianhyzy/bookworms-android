package gay.ian.bookworms.data.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import gay.ian.bookworms.domain.CredentialRepository
import gay.ian.bookworms.domain.Source
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Only ciphertext lives on disk; the AES key cannot leave Android Keystore. */
class KeystoreCredentialRepository(context: Context) : CredentialRepository {
    private val directory = File(context.noBackupFilesDir, "credentials").apply { mkdirs() }
    private val lock = Mutex()
    private fun alias(source: Source) = "bookworms.credentials.v1." + source.name.lowercase()
    private fun file(source: Source) = AtomicFile(File(directory, source.name.lowercase() + ".vault"))
    private fun key(source: Source, create: Boolean): SecretKey? {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias(source), null) as? SecretKey)?.let { return it }
        if (!create) return null
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias(source), KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build())
            generateKey()
        }
    }
    override suspend fun read(source: Source): String? = withContext(Dispatchers.IO) {
        lock.withLock {
            val target = file(source)
            if (!target.baseFile.exists()) return@withLock null
            try {
                val bytes = target.readFully()
                require(bytes.size in 30..16_384 && bytes[0].toInt() == 1)
                val secretKey = key(source, false) ?: error("Unavailable credential key")
                Cipher.getInstance("AES/GCM/NoPadding").run {
                    init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, bytes.copyOfRange(1, 13)))
                    updateAAD(source.name.toByteArray(Charsets.UTF_8))
                    doFinal(bytes.copyOfRange(13, bytes.size)).toString(Charsets.UTF_8)
                }
            } catch (_: Exception) {
                // Keystore invalidation is resolved by reconnecting, never by retaining unusable ciphertext.
                target.delete()
                runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias(source)) } }
                null
            }
        }
    }
    override suspend fun write(source: Source, secret: String) = withContext(Dispatchers.IO) {
        require(secret.isNotBlank() && secret.toByteArray().size <= 8_192) { "Credential is empty or too long." }
        lock.withLock {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, key(source, true))
                updateAAD(source.name.toByteArray(Charsets.UTF_8))
            }
            val bytes = byteArrayOf(1) + cipher.iv + cipher.doFinal(secret.toByteArray(Charsets.UTF_8))
            val target = file(source)
            val stream = target.startWrite()
            try { stream.write(bytes); target.finishWrite(stream) }
            catch (failure: Exception) { target.failWrite(stream); throw failure }
        }
    }
    override suspend fun remove(source: Source) = withContext(Dispatchers.IO) {
        lock.withLock {
            file(source).delete()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias(source)) }
            Unit
        }
    }
}
