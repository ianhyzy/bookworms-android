package gay.ian.bookworms.data.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import gay.ian.bookworms.domain.Source
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore

@RunWith(AndroidJUnit4::class)
class KeystoreCredentialRepositoryTest {
    @Test fun ciphertextStaysOutOfBackupsAndAnInvalidatedKeyReadsAsMissing() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val vault = KeystoreCredentialRepository(context)
        val fixture = "fictional-test-credential"
        try {
            vault.write(Source.HARDCOVER, fixture)
            assertEquals(fixture, vault.read(Source.HARDCOVER))
            // Android never backs up noBackupFilesDir, so the ciphertext can't reach another device.
            val file = File(context.noBackupFilesDir, "credentials/hardcover.vault")
            assertTrue(file.isFile)
            assertFalse(file.readBytes().toString(Charsets.UTF_8).contains(fixture))
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry("bookworms.credentials.v1.hardcover") }
            assertNull(vault.read(Source.HARDCOVER))
            vault.write(Source.HARDCOVER, fixture)
            assertEquals(fixture, vault.read(Source.HARDCOVER))
        } finally { vault.remove(Source.HARDCOVER) }
    }

    @Test fun removeFailsWhileTheVaultFileRemains() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val vault = KeystoreCredentialRepository(context)
        // A non-empty directory in the vault file's place can't be deleted.
        val blocked = File(context.noBackupFilesDir, "credentials/cwa.vault")
        try {
            File(blocked, "fixture").apply { parentFile!!.mkdirs(); writeText("fictional") }
            try { vault.remove(Source.CWA); fail("Expected remove to fail while the file remains") }
            catch (_: java.io.IOException) { }
            assertTrue(blocked.exists())
        } finally { blocked.deleteRecursively() }
        vault.remove(Source.CWA)
    }

    @Test fun replaceSavesOnlyOverTheExpectedSecret() = runBlocking {
        val vault = KeystoreCredentialRepository(ApplicationProvider.getApplicationContext())
        try {
            vault.write(Source.HARDCOVER, "fictional-login-1")
            assertTrue(vault.replace(Source.HARDCOVER, "fictional-login-1", "fictional-login-2"))
            assertEquals("fictional-login-2", vault.read(Source.HARDCOVER))
            assertFalse(vault.replace(Source.HARDCOVER, "fictional-login-1", "fictional-login-3"))
            assertEquals("fictional-login-2", vault.read(Source.HARDCOVER))
            vault.remove(Source.HARDCOVER)
            assertFalse("A removed login is never restored", vault.replace(Source.HARDCOVER, "fictional-login-2", "fictional-login-3"))
            assertNull(vault.read(Source.HARDCOVER))
        } finally { vault.remove(Source.HARDCOVER) }
    }
}
