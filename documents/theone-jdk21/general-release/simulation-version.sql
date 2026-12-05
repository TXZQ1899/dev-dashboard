CREATE TABLE IF NOT EXISTS ops_simulation_release_version (
    request_id BIGINT NOT NULL,
    app_version_id BIGINT NOT NULL,
    code_version VARCHAR(255) NOT NULL,
    PRIMARY KEY (request_id),
    UNIQUE KEY simulation_app_version (app_version_id),
    UNIQUE KEY simulation_code_version (code_version)
) ENGINE=InnoDB DEFAULT CHARSET=ascii;
