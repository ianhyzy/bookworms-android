package gay.ian.bookworms.data.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import gay.ian.bookworms.domain.CredentialRepository
import gay.ian.bookworms.domain.Source
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.KeyStore
import javax.crypto.AEADBadTagException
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
    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun key(source: Source, create: Boolean): SecretKey? {
        (keyStore().getKey(alias(source), null) as? SecretKey)?.let { return it }
        if (!create) return null
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias(source), KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build())
            generateKey()
        }
    }
    override suspend fun read(source: Source): String? = withContext(Dispatchers.IO) { lock.withLock { open(source) } }

    override suspend fun write(source: Source, secret: String) = withContext(Dispatchers.IO) { lock.withLock { save(source, secret) } }

    override suspend fun replace(source: Source, expected: String, secret: String) = withContext(Dispatchers.IO) {
        lock.withLock { (open(source) == expected).also { if (it) save(source, secret) } }
    }

    /**
     * Decrypts the saved secret; call with [lock] held. A secret that can never be decrypted, because
     * its file is malformed or its key is gone or no longer matches, is deleted and reads as `null`:
     * Keystore invalidation is resolved by reconnecting, never by retaining unusable ciphertext.
     * Every other failure, such as Keystore being briefly unavailable after boot, throws and keeps
     * the secret, so a failed read never signs the reader out.
     */
    private fun open(source: Source): String? {
        val target = file(source)
        if (!target.baseFile.exists()) return null
        val bytes = target.readFully()
        val secretKey = if (bytes.size in 30..16_384 && bytes[0].toInt() == 1) key(source, false) else null
        if (secretKey == null) { delete(source); return null }
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, bytes.copyOfRange(1, 13)))
                updateAAD(source.name.toByteArray(Charsets.UTF_8))
                doFinal(bytes.copyOfRange(13, bytes.size)).toString(Charsets.UTF_8)
            }
        } catch (_: KeyPermanentlyInvalidatedException) { delete(source); null }
        catch (_: AEADBadTagException) { delete(source); null }
    }

    /**
     * Deletes the ciphertext, then its key; call with [lock] held. Throws when the file is still
     * there afterward, because the secret is then still saved. Without the file the secret is gone,
     * so a key that fails to delete doesn't fail Disconnect: the next save reuses it.
     */
    private fun delete(source: Source) {
        val target = file(source)
        target.delete()
        if (target.baseFile.exists()) throw IOException("The saved credential could not be deleted.")
        runCatching { keyStore().deleteEntry(alias(source)) }
    }

    private fun save(source: Source, secret: String) {
        require(secret.isNotBlank() && secret.toByteArray().size <= 8_192) { "Credential is empty or too long." }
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

    override suspend fun remove(source: Source) = withContext(Dispatchers.IO) {
        lock.withLock { delete(source) }
    }
}
