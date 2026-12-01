package fr.dca.garagedoor

import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.MqttCallback
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocketFactory

/**
 * Pilotage Meross par le cloud (comme l'appli Meross hors de la maison) :
 * MQTT sécurisé (TLS, port 443) vers le serveur de l'appareil.
 * Identifiants : l'id utilisateur et la clé du compte (mot de passe MQTT = md5(userid + clé)).
 * Même protocole que la bibliothèque meross_iot.
 */
object MerossCloud {

    /** Identifiant d'appli, fixe pour toute la durée de vie du processus. */
    private val appId: String = MerossClient.md5("API" + UUID.randomUUID())

    private var client: MqttClient? = null
    private var clientKey: String? = null
    private val pending = ConcurrentHashMap<String, Pair<CountDownLatch, Array<JSONObject?>>>()

    @Synchronized
    fun request(
        userId: String, key: String, domain: String, uuid: String,
        method: String, namespace: String, payload: JSONObject,
    ): JSONObject {
        val c = connect(userId, key, domain)
        val messageId = MerossClient.md5(UUID.randomUUID().toString())
        val ts = System.currentTimeMillis() / 1000
        val msg = JSONObject()
            .put("header", JSONObject()
                .put("from", responseTopic(userId))
                .put("messageId", messageId)
                .put("method", method)
                .put("namespace", namespace)
                .put("payloadVersion", 1)
                .put("sign", MerossClient.md5(messageId + key + ts))
                .put("timestamp", ts)
                .put("triggerSrc", "Android")
                .put("uuid", uuid))
            .put("payload", payload)

        val latch = CountDownLatch(1)
        val box = arrayOfNulls<JSONObject>(1)
        pending[messageId] = latch to box
        try {
            c.publish("/appliance/$uuid/subscribe",
                MqttMessage(msg.toString().toByteArray(Charsets.UTF_8)).apply { qos = 1 })
            if (!latch.await(12, TimeUnit.SECONDS))
                throw IOException("pas de réponse de la porte (hors ligne ?)")
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            disconnect()
            throw IOException("cloud Meross injoignable")
        } finally {
            pending.remove(messageId)
        }
        val res = box[0] ?: throw IOException("réponse vide")
        val header = res.optJSONObject("header")
        if (header?.optString("method") == "ERROR")
            throw IOException("erreur Meross ${res.optJSONObject("payload")?.optJSONObject("error") ?: ""}")
        return res.optJSONObject("payload") ?: JSONObject()
    }

    private fun responseTopic(userId: String) = "/app/$userId-$appId/subscribe"

    private fun connect(userId: String, key: String, domain: String): MqttClient {
        val id = "$userId|$domain"
        client?.let { if (it.isConnected && clientKey == id) return it }
        disconnect()

        val host = domain.removePrefix("https://").removePrefix("http://").substringBefore('/')
        val c = MqttClient("ssl://$host:443", "app:$appId", MemoryPersistence())
        val opts = MqttConnectOptions().apply {
            userName = userId
            password = MerossClient.md5(userId + key).toCharArray()
            isCleanSession = true
            connectionTimeout = 10
            keepAliveInterval = 30
            mqttVersion = MqttConnectOptions.MQTT_VERSION_3_1_1
            socketFactory = SSLSocketFactory.getDefault()
        }
        c.setCallback(object : MqttCallback {
            override fun connectionLost(cause: Throwable?) {}
            override fun deliveryComplete(token: IMqttDeliveryToken?) {}
            override fun messageArrived(topic: String?, message: MqttMessage?) {
                val json = runCatching { JSONObject(String(message?.payload ?: return, Charsets.UTF_8)) }
                    .getOrNull() ?: return
                val mid = json.optJSONObject("header")?.optString("messageId") ?: return
                pending[mid]?.let { (latch, box) -> box[0] = json; latch.countDown() }
            }
        })
        try {
            c.connect(opts)
            c.subscribe(arrayOf(responseTopic(userId), "/app/$userId/subscribe"), intArrayOf(1, 1))
        } catch (e: Exception) {
            runCatching { c.close() }
            throw IOException("connexion au cloud Meross refusée (${e.message})")
        }
        client = c
        clientKey = id
        return c
    }

    /** Ferme la connexion (écran quitté). */
    @Synchronized
    fun disconnect() {
        client?.let { c ->
            runCatching { if (c.isConnected) c.disconnect(1000) }
            runCatching { c.close() }
        }
        client = null
        clientKey = null
    }
}
