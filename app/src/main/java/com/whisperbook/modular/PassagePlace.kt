package com.whisperbook.modular

/**
 * Where one passage's Voice steps run: its first step records where it ran, and a later step runs
 * there too ([StageRouting.continuing]). One per passage, and per try of it.
 */
class PassagePlace {
    /** Where the passage's steps run: set by its first step, or by a restart to where it moved. */
    @Volatile var madeAt: Where? = null

    companion object {
        /** How many times one passage may start again before it fails. */
        const val MAX_RESTARTS = 2

        /**
         * Runs one passage's [steps] with a new place; when a step finds that the passage must
         * move ([PassageMoved]), all of them again from the first, with a new place set to where it
         * moved, so its first step is not tried where it just failed. Any other failure is the
         * passage's own.
         */
        internal suspend fun <T> voiced(
            onMoved: (PassageMoved) -> Unit = {},
            steps: suspend (PassagePlace) -> T,
        ): T {
            var restarts = 0
            var movedTo: Where? = null
            while (true) {
                try {
                    return steps(PassagePlace().apply { madeAt = movedTo })
                } catch (moved: PassageMoved) {
                    if (restarts++ >= MAX_RESTARTS)
                        throw IllegalStateException(
                            "This passage kept moving between this phone and the server. Try again.",
                            moved,
                        )
                    onMoved(moved)
                    movedTo = moved.now.takeIf { it == Where.LOCAL }
                }
            }
        }

        /**
         * Voices [held], a render request made earlier, where not known. When the Voice that runs
         * now refuses it as another Voice's (`invalid_render`: one Voice's synthesis accepts only
         * its own preparation), the passage is prepared again where it runs now and that is voiced.
         * Returns the render request voiced and its synthesis.
         */
        internal fun <Ref, Take> voiceHeld(
            place: PassagePlace,
            held: Ref,
            prepare: (PassagePlace) -> Ref,
            synthesize: (Ref, PassagePlace) -> Take,
        ): Pair<Ref, Take> =
            try {
                held to synthesize(held, place)
            } catch (refused: ProcessorFailure) {
                if (refused.code != "invalid_render") throw refused
                val made = prepare(place)
                made to synthesize(made, place)
            }
    }
}

/**
 * A step cannot run where its passage's input was made ([madeAt]), and runs at [now] instead: the
 * passage starts again there, from its first step.
 */
internal class PassageMoved(val madeAt: Where, val now: Where) :
    IllegalStateException("A passage made at $madeAt starts again at $now")
