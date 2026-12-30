package com.magnity.viewer.pipeline

/** Choices made while one worker is still busy with an earlier one: only the newest is kept. */
class LatestOnly<T : Any> {
    private var next: T? = null
    private var running = false

    val busy: Boolean @Synchronized get() = running
    /** Whether a newer choice than the one being worked on is there. */
    val waiting: Boolean @Synchronized get() = next != null

    /** [v] replaces what was waiting; true = no worker runs yet, the caller starts it. */
    @Synchronized fun offer(v: T): Boolean {
        next = v
        return !running.also { running = true }
    }

    @Synchronized fun peek(): T? = next

    /** The newest choice; null = none, and the worker is over. */
    @Synchronized fun take(): T? = next.also { next = null; if (it == null) running = false }

    /** After a worker that failed: nothing waits, nobody runs. */
    @Synchronized fun clear() { next = null; running = false }
}
