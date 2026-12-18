package com.opsirra.integration.ports;

import com.opsirra.integration.domain.Source;

public interface Destinations {
    void validate(Source source);
}
