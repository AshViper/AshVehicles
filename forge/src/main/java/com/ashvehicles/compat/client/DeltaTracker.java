package com.ashvehicles.compat.client;

/** The one question 1.21.1's DeltaTracker is asked here. */
public interface DeltaTracker {
    float getGameTimeDeltaPartialTick(boolean runsWhenPaused);
}
