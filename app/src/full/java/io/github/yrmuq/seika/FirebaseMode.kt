package io.github.yrmuq.seika

import com.google.firebase.*
import com.google.firebase.messaging.*
import kotlinx.coroutines.delay

object FirebaseMode {
    fun enable(h: Hub, a: Account) = h.task {
        val version = h.alerts.ticket(a)
        if (!h.alerts.expects(a, "firebase", version)) return@task
        val conf = Obj(a.request("meta")).getJSONObject("firebase")
        if (!h.alerts.expects(a, "firebase", version)) return@task
        val appId =
            conf.str("dev_app_id").takeIf { it.isNotBlank() && BuildConfig.BUILD_TYPE == "dev" }
                ?: conf.getString("app_id")
        val name = conf.getString("project_id")
        val app =
            FirebaseApp.getApps(h.app).find { it.options.projectId == name }
                ?: run {
                    val options =
                        FirebaseOptions.Builder()
                            .setApplicationId(appId)
                            .setProjectId(name)
                            .setApiKey(conf.getString("api_key"))
                            .setGcmSenderId(conf.getString("sender_id"))
                            .build()
                    if (FirebaseApp.getApps(h.app).isEmpty())
                        FirebaseApp.initializeApp(h.app, options)
                    else FirebaseApp.initializeApp(h.app, options, name)
                }
        app.get(FirebaseMessaging::class.java)
            .token
            .addOnSuccessListener { token ->
                if (h.alerts.expects(a, "firebase", version))
                    h.alerts.register(a, "firebase", token, version)
            }
            .addOnFailureListener {
                if (h.alerts.expects(a, "firebase", version))
                    h.error = "[SEIKA-MOB-1103] " + t("Push registration failed")
            }
    }
}

class Messaging : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        hub.alerts.wake(Obj(message.data))
    }

    override fun onNewToken(token: String) {
        hub.task {
            while (!hub.ready) delay(100)
            hub.accounts
                .filter { hub.alerts.wanted(it) == "firebase" }
                .forEach { FirebaseMode.enable(hub, it) }
        }
    }
}
