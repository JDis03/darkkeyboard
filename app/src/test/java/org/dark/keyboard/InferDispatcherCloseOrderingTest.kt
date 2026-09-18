package org.dark.keyboard

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Regresión para el fix de DarkIME2.onDestroy(): antes, suggestionEngine.close()
 * (que cierra el Interpreter nativo de TFLite) se llamaba directamente desde
 * onDestroy() sin ninguna relación con inferDispatcher, el dispatcher de un
 * solo hilo (Dispatchers.IO.limitedParallelism(1)) donde corren las
 * inferencias T5. Cancelar el suggestionJob de la coroutine que dispara una
 * inferencia NO interrumpe una llamada nativa bloqueante (interp.run()) ya en
 * curso -- la cancelación de kotlinx.coroutines es cooperativa, no preemptiva.
 * Si el IME se destruye justo mientras una inferencia sigue corriendo, cerrar
 * el Interpreter en paralelo con esa llamada nativa es undefined behavior
 * (riesgo real de crash nativo).
 *
 * El fix envuelve el close() en runBlocking(inferDispatcher) — al ser el
 * MISMO dispatcher de un solo hilo que ejecuta las inferencias, encolar el
 * close() ahí garantiza que se ejecuta DESPUÉS de que cualquier tarea previa
 * en ese hilo termine (orden FIFO de un dispatcher con limitedParallelism(1)),
 * sin necesitar un mutex explícito.
 *
 * Este test no puede instanciar DarkIME2 (requiere el framework completo de
 * InputMethodService) ni el Interpreter real de TFLite, así que valida el
 * invariante de concurrencia en sí mismo: usando el mismo tipo de dispatcher
 * real que producción, confirma que una tarea "close" encolada en él nunca
 * corre mientras una tarea previa ("inferencia") sigue bloqueando ese único
 * hilo, y que corre inmediatamente después de que esa tarea libera el hilo.
 */
class InferDispatcherCloseOrderingTest {

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `una tarea encolada en el mismo dispatcher single-thread espera a que termine la tarea previa antes de correr`() {
        val dispatcher = Dispatchers.IO.limitedParallelism(1)
        val events = CopyOnWriteArrayList<String>()
        val taskStarted = CountDownLatch(1)
        val releaseTask = CountDownLatch(1)

        // Simula una "inferencia en curso": ocupa el único hilo del
        // dispatcher con una llamada bloqueante real (igual que interp.run()
        // nativo) que no libera el hilo hasta que el test lo decida.
        val scope = CoroutineScope(dispatcher)
        scope.launch {
            events.add("inference-start")
            taskStarted.countDown()
            assertTrue(
                "la señal de liberación nunca llegó (deadlock del propio test)",
                releaseTask.await(5, TimeUnit.SECONDS)
            )
            events.add("inference-end")
        }
        assertTrue(
            "la tarea de 'inferencia' simulada nunca llegó a arrancar",
            taskStarted.await(2, TimeUnit.SECONDS)
        )

        // El "close" (igual que suggestionEngine.close() en onDestroy) se
        // encola en el MISMO dispatcher. Se lanza en un hilo de test aparte
        // porque runBlocking bloquearía este hilo indefinidamente mientras
        // la inferencia simulada sigue reteniendo el único hilo del
        // dispatcher.
        val closeThread = Thread {
            runBlocking(dispatcher) {
                events.add("close-ran")
            }
        }
        closeThread.start()

        // Margen para que el hilo de close intente encolarse y quede
        // bloqueado esperando su turno. Sin el fix (close() corriendo en un
        // dispatcher/hilo distinto, en paralelo), "close-ran" ya estaría en
        // events en este punto, ANTES de liberar la inferencia -- eso es
        // exactamente la race que el fix elimina.
        Thread.sleep(150)
        val closeRanBeforeInferenceFinished = events.contains("close-ran")

        releaseTask.countDown()
        closeThread.join(5_000)

        assertFalse(
            "close-ran corrió mientras la inferencia seguía bloqueando el dispatcher — " +
                "esto es la race de cierre que el fix debe eliminar",
            closeRanBeforeInferenceFinished
        )
        assertEquals(listOf("inference-start", "inference-end", "close-ran"), events.toList())
    }
}
