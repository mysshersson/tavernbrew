package com.tavernbrew.aging;

import com.tavernbrew.component.BrewData;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

/**
 * Duck interface implemented on vanilla BarrelBlockEntity via BarrelBlockEntityMixin
 * to store and persist an immutable zero-tick BarrelData batch passport, plus transient
 * open-session resume state so peeking at a barrel never interrupts aging.
 */
public interface BarrelPassportHolder {
    @Nullable BarrelData tavernbrew$getPassport();

    void tavernbrew$setPassport(@Nullable BarrelData passport);

    void tavernbrew$setOpenResumes(@Nullable Map<BrewData, BarrelAgingHelper.OpenResume> resumes);

    @Nullable Map<BrewData, BarrelAgingHelper.OpenResume> tavernbrew$takeOpenResumes();
}
