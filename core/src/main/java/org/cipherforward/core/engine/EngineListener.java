package org.cipherforward.core.engine;

/** Receives progress. Called from the engine's thread. Texts never contain message content or passwords. */
public interface EngineListener {
    enum State { STOPPED, CONNECTING, WATCHING, FORWARDING, RETRYING, ERROR }

    enum Level { INFO, WARNING, ERROR }

    void onState(State state, String detail);

    void onEvent(Level level, String text);
}
