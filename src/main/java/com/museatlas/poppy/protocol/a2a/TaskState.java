package com.museatlas.poppy.protocol.a2a;

/** POPPY delegated-task lifecycle. */
public enum TaskState {
    SUBMITTED, WORKING, INPUT_REQUIRED, COMPLETED, FAILED, CANCELED;

    public boolean isTerminal() {
        return this == COMPLETED || this == FAILED || this == CANCELED;
    }
}
