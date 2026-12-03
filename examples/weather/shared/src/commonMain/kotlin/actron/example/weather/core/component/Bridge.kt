package actron.example.weather.core.component

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** The parent owns the subscription; the child can only publish transient news. */
class ParentBridge<News : Any> {
    private val messages = MutableSharedFlow<News>(extraBufferCapacity = 64)
    val news = messages.asSharedFlow()
    val endpoint = BridgeEndpoint(messages)
}

class BridgeEndpoint<News : Any> internal constructor(
    private val messages: MutableSharedFlow<News>,
) {
    suspend fun publish(news: News) = messages.emit(news)
}
