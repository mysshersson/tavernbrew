package com.tavernbrew.aging;

import org.jetbrains.annotations.Nullable;

/**
 * Duck interface implemented on vanilla BarrelBlockEntity via BarrelBlockEntityMixin
 * to store and persist an immutable zero-tick BarrelData batch passport.
 */
public interface BarrelPassportHolder {
    @Nullable BarrelData tavernbrew$getPassport();

    void tavernbrew$setPassport(@Nullable BarrelData passport);
}
