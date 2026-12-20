package io.github.yrmuq.seika
object FirebaseMode {
    fun enable(h: Hub, a: Account) {
        h.alerts.register(a, "websocket", a.key)
    }
}
