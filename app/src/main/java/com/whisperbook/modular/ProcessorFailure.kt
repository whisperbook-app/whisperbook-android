package com.whisperbook.modular

/** Preserves the processor's typed failure while giving an actionable model-specific message. */
internal class ProcessorFailure(
    val module: String,
    val operation: String,
    val profileId: String,
    val code: String,
    val detail: String,
) : IllegalStateException(message(module, profileId, code, detail, false)) {
    fun userMessage(existingBook: Boolean): String = message(module, profileId, code, detail, existingBook)

    companion object {
        const val CHARACTER_MODEL_HINT = "Currently supports short chapters and small casts. For long books, turn this off to use fast local character analysis."

        private fun message(module: String, profileId: String, code: String, detail: String, existingBook: Boolean): String {
            if (module != "cast" || profileId.isBlank() || profileId == "default" || code !in setOf("resource_exhausted", "limit_exceeded")) return detail
            val retry = if (existingBook) "import a new copy of this book" else "retry this import"
            return "Experimental character analysis reached a model limit; it currently supports short chapters and small casts. In Models, turn off ‘Neural character proposals for new imports’, then $retry to use fast local character analysis."
        }
    }
}
