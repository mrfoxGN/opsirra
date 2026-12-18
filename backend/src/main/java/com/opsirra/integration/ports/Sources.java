package com.opsirra.integration.ports;

import com.opsirra.integration.domain.Source;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface Sources extends JpaRepository<Source, UUID> {}
