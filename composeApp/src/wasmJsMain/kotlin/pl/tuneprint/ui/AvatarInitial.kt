@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package pl.tuneprint.ui

@JsFun("(name) => new Intl.Segmenter().segment(name).containing(0)?.segment ?? ''")
private external fun firstGrapheme(name: String): String

internal actual fun avatarInitial(name: String): String = firstGrapheme(name).uppercase()
