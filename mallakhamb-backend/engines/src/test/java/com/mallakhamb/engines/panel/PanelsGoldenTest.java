package com.mallakhamb.engines.panel;

import static com.mallakhamb.engines.testing.EngineVectors.check;

import org.junit.jupiter.api.Test;

/** The panel engine against every committed vector of {@code golden/cop-2022-11/panel}. */
class PanelsGoldenTest {

    @Test
    void seatedPanelSize() {
        check("panel", "seatedPanelSize", c -> Panels.seatedPanelSize(c.arg(0), c.arg(1)));
    }

    @Test
    void seatsFor() {
        check("panel", "seatsFor", c -> Panels.seatsFor(c.arg(0)));
    }

    @Test
    void evaluatorSeats() {
        check("panel", "evaluatorSeats", c -> Panels.evaluatorSeats(c.arg(0)));
    }

    @Test
    void withTimeKeeper() {
        check("panel", "withTimeKeeper", c -> Panels.withTimeKeeper(c.arg(0)));
    }

    @Test
    void sizeFor() {
        check("panel", "sizeFor", c -> Panels.sizeFor(c.arg(0), c.arg(1), c.arg(2)));
    }

    @Test
    void panelsForType() {
        check("panel", "panelsForType", c -> Panels.panelsForType(c.arg(0), c.arg(1)));
    }

    @Test
    void planForPlace() {
        check("panel", "planForPlace", c -> Panels.planForPlace(c.arg(0), c.arg(1)));
    }

    @Test
    void finalsPanelSeats() {
        check("panel", "finalsPanelSeats", c -> Panels.finalsPanelSeats(c.arg(0), c.arg(1)));
    }
}
