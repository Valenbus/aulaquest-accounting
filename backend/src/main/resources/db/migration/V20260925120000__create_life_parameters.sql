CREATE TABLE life_parameters (
    id CHAR(36) NOT NULL,
    parameter_code VARCHAR(6) NOT NULL,
    parameter_version BIGINT NOT NULL,
    initial_lives INT NOT NULL,
    max_lives INT NOT NULL,
    created_datetime DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    created_user CHAR(36) NOT NULL,
    last_updated_datetime DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    last_updated_user CHAR(36) NOT NULL,
    is_active TINYINT(1) NOT NULL DEFAULT 1,
    deleted_datetime DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uq_life_parameters_code (parameter_code),
    CONSTRAINT ck_life_parameters CHECK (
        parameter_version >= 0 AND initial_lives >= 0 AND max_lives >= initial_lives
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
