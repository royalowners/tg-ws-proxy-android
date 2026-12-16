package org.ownersss.tgws.update

private const val REPOSITORY = "royalowners/tg-ws-proxy-android"
internal const val REPOSITORY_URL = "https://github.com/$REPOSITORY"
internal const val LATEST_RELEASE_API = "https://api.github.com/repos/$REPOSITORY/releases/latest"

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object Unavailable : UpdateState
    data object RateLimited : UpdateState
    data object Invalid : UpdateState
    data object Error : UpdateState
    data class Current(val tag: String) : UpdateState
    data class Downloading(val tag: String) : UpdateState
    data class Available(val tag: String, val digest: String? = null, val failed: Boolean = false) : UpdateState
}
