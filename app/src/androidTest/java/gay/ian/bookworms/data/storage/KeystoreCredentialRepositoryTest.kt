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
    @Test fun ciphertextIsDeviceOnlyAndInvalidationRequiresReconnect() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val vault = KeystoreCredentialRepository(context)
        val fixture = "fictional-test-credential"
        try {
            vault.write(Source.HARDCOVER, fixture)
            assertEquals(fixture, vault.read(Source.HARDCOVER))
            val disk = File(context.noBackupFilesDir, "credentials/hardcover.vault").readBytes()
            assertFalse(disk.toString(Charsets.UTF_8).contains(fixture))
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry("bookworms.credentials.v1.hardcover") }
            assertNull(vault.read(Source.HARDCOVER))
            vault.write(Source.HARDCOVER, fixture)
            assertEquals(fixture, vault.read(Source.HARDCOVER))
        } finally { vault.remove(Source.HARDCOVER) }
    }
}
