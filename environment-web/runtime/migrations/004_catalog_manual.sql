CREATE TABLE IF NOT EXISTS catalog_unit_manual (
  unit_id CHAR(36) CHARACTER SET ascii PRIMARY KEY,
  domain_id CHAR(36) CHARACTER SET ascii,
  FOREIGN KEY (unit_id) REFERENCES deployment_unit(id),
  FOREIGN KEY (domain_id) REFERENCES business_domain(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
CREATE TABLE IF NOT EXISTS catalog_instance_manual (
  instance_id CHAR(36) CHARACTER SET ascii PRIMARY KEY,
  environment VARCHAR(20),
  role VARCHAR(255),
  FOREIGN KEY (instance_id) REFERENCES deployment_instance(id),
  CHECK (environment IS NULL OR environment IN ('TEST','SIMULATION','PRODUCT','UNIDENTIFIED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
