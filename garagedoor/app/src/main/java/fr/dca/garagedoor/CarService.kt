package fr.dca.garagedoor

import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Template
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.Executors

/**
 * Android Auto (catégorie IoT) : un écran avec l'état de la porte
 * et un gros bouton Ouvrir / Fermer.
 */
class CarService : CarAppService() {
    override fun createHostValidator(): HostValidator = HostValidator.ALLOW_ALL_HOSTS_VALIDATOR

    override fun onCreateSession(): Session = object : Session() {
        override fun onCreateScreen(intent: Intent): Screen = GarageCarScreen(carContext)
    }
}

class GarageCarScreen(ctx: CarContext) : Screen(ctx), DefaultLifecycleObserver {

    private val prefs = Prefs(ctx)
    private val handler = Handler(Looper.getMainLooper())
    private val pool = Executors.newSingleThreadExecutor()

    private var isOpen: Boolean? = null
    private var error: String? = null
    private var movingUntil = 0L
    @Volatile private var busy = false

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, REFRESH_MS)
        }
    }

    init { lifecycle.addObserver(this) }

    override fun onStart(owner: LifecycleOwner) { handler.removeCallbacks(tick); handler.post(tick) }
    override fun onStop(owner: LifecycleOwner) {
        handler.removeCallbacks(tick)
        pool.execute { MerossCloud.disconnect() }
    }
    override fun onDestroy(owner: LifecycleOwner) { handler.removeCallbacksAndMessages(null); pool.shutdown() }

    private fun refresh() {
        val d = prefs.garage ?: return
        if (busy) return
        busy = true
        pool.execute {
            val r = runCatching { MerossClient(prefs).isOn(d) }
            handler.post {
                busy = false
                r.onSuccess {
                    if (isOpen != null && it != isOpen) movingUntil = 0
                    isOpen = it; error = null
                }.onFailure { isOpen = null; error = it.message }
                invalidate()
            }
        }
    }

    private fun send(open: Boolean) {
        val d = prefs.garage ?: return
        movingUntil = System.currentTimeMillis() + 25_000
        invalidate()
        pool.execute {
            val r = runCatching { MerossClient(prefs).set(d, open) }
            handler.post {
                r.onSuccess {
                    CarToast.makeText(carContext, if (open) "Ouverture de la porte…" else "Fermeture de la porte…",
                        CarToast.LENGTH_LONG).show()
                }.onFailure {
                    movingUntil = 0
                    CarToast.makeText(carContext, "Échec : ${it.message}", CarToast.LENGTH_LONG).show()
                }
                invalidate()
            }
        }
    }

    private fun action(title: String, open: Boolean, color: CarColor) = Action.Builder()
        .setTitle(title)
        .setBackgroundColor(color)
        .setOnClickListener { send(open) }
        .build()

    override fun onGetTemplate(): Template {
        val d = prefs.garage
            ?: return MessageTemplate.Builder("Configure ta porte dans l'appli GarageDoor sur le téléphone.")
                .setTitle("GarageDoor").setHeaderAction(Action.APP_ICON).build()

        val moving = System.currentTimeMillis() < movingUntil
        val message = when {
            moving -> "La porte est en mouvement…"
            error != null -> "Porte injoignable ($error)."
            isOpen == true -> "La porte est OUVERTE"
            isOpen == false -> "La porte est FERMÉE"
            else -> "Lecture de l'état…"
        }
        val b = MessageTemplate.Builder(message)
            .setTitle("🚪 ${d.name}")
            .setHeaderAction(Action.APP_ICON)
        if (!moving) {
            when (isOpen) {
                true -> b.addAction(action("Fermer", false, CarColor.GREEN))
                false -> b.addAction(action("Ouvrir", true, CarColor.BLUE))
                null -> if (error == null) {
                    b.addAction(action("Ouvrir", true, CarColor.BLUE))
                    b.addAction(action("Fermer", false, CarColor.GREEN))
                }
            }
        }
        return b.build()
    }

    companion object { private const val REFRESH_MS = 5_000L }
}
