package de.drhadrian.oNetwork.api.module;

/** A scheduled task owned by a module or the core; cancelled automatically when its owner stops. */
@FunctionalInterface
public interface TaskHandle {

    /** Stops the task; a run already started finishes, no further runs happen. */
    void cancel();
}
