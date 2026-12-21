package com.opsirra.investigation;

import java.util.Set;

/** A module owns the exact metadata and evidence vocabulary of its producers. */
public interface EvidencePolicy {
    Set<InvestigationAgent.Metadata> producers();
    boolean permits(Evidence evidence);
}
