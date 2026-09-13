package org.dark.keyboard.suggestions

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * Tests de ModelDownloader.checksum() — la función SHA256 pura (java.io.File +
 * MessageDigest, sin Context/Android) que respalda verifyChecksum().
 *
 * No requiere Robolectric: opera sobre java.io.File real en el filesystem
 * temporal de la JVM.
 *
 * Contexto del bug que esto previene: ModelDownloader.verifyChecksum() estaba
 * completamente implementado pero nunca se llamaba desde ningún lado — el
 * modelo T5 de 34MB descargado desde GitHub Releases se cargaba directo en el
 * Interpreter de TFLite sin verificar su integridad. Ahora se llama tanto al
 * terminar una descarga (ModelDownloader.download) como justo antes de cargar
 * el modelo (TFLiteReRanker.initialize), y en cualquiera de los dos casos un
 * mismatch borra el archivo en vez de dejarlo en disco sin verificar. Estos
 * tests cubren la función de hashing en la que se apoya esa verificación.
 */
class ModelDownloaderChecksumTest {

    private fun tempFileWithContent(content: ByteArray): File {
        val f = File.createTempFile("checksum_test_", ".bin")
        f.writeBytes(content)
        f.deleteOnExit()
        return f
    }

    @Test fun `checksum calcula SHA256 correcto (valor de referencia verificado con sha256sum y hashlib)`() {
        val file = tempFileWithContent("hello darkkeyboard".toByteArray(Charsets.UTF_8))
        val expected = "d4e4235ad11d3b5a1773b3b27dfa99c22601b04ad34645340f843a91cb65846c"
        assertEquals(expected, ModelDownloader.checksum(file))
    }

    @Test fun `checksum es determinista para el mismo contenido`() {
        val fileA = tempFileWithContent("same content".toByteArray())
        val fileB = tempFileWithContent("same content".toByteArray())
        assertEquals(ModelDownloader.checksum(fileA), ModelDownloader.checksum(fileB))
    }

    @Test fun `checksum distingue contenido distinto (deteccion de corrupcion o manipulacion)`() {
        val original = tempFileWithContent("modelo real".toByteArray())
        val corrupted = tempFileWithContent("modelo real ".toByteArray())  // 1 byte de mas
        assertNotEquals(ModelDownloader.checksum(original), ModelDownloader.checksum(corrupted))
    }

    @Test fun `checksum de archivo inexistente retorna string vacio, nunca crashea`() {
        val missing = File(File.createTempFile("does_not_exist_", "").parentFile, "no_existe_${System.nanoTime()}.tflite")
        assertFalse(missing.exists())
        assertEquals("", ModelDownloader.checksum(missing))
    }

    @Test fun `checksum de archivo vacio es el SHA256 conocido de cero bytes`() {
        val empty = tempFileWithContent(ByteArray(0))
        // SHA256("") -- valor bien conocido, sin depender de un calculo externo.
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            ModelDownloader.checksum(empty)
        )
    }

    @Test fun `EXPECTED_CHECKSUM tiene formato SHA256 valido (64 hex chars, minuscula)`() {
        // No verificamos el valor en si (lo genera ml_pipeline/train_model.py al
        // entrenar el modelo real) -- solo que el formato es el correcto para no
        // romper silenciosamente la comparacion equalsIgnoreCase en verifyChecksum().
        val checksumField = ModelDownloader::class.java.getDeclaredField("EXPECTED_CHECKSUM")
        checksumField.isAccessible = true
        val value = checksumField.get(ModelDownloader) as String
        assertEquals(64, value.length)
        assertTrue("EXPECTED_CHECKSUM debe ser hex minuscula: $value", value.matches(Regex("^[a-f0-9]{64}$")))
    }
}
