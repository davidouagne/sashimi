CREATE TABLE department (id INT NOT NULL ENABLE VALIDATE, PRIMARY KEY (id)) TABLESPACE "CORE_DATA" LOGGING;
CREATE TABLE oracle_dbms_metadata (
    id INT NOT NULL ENABLE VALIDATE,
    department_id INT,
    CONSTRAINT pk_visit PRIMARY KEY (id) USING INDEX pk_visit ENABLE VALIDATE,
    CONSTRAINT fk_dept FOREIGN KEY (department_id) REFERENCES department(id) ON DELETE SET NULL NORELY ENABLE VALIDATE
) TABLESPACE "CORE_DATA" LOGGING;
CREATE INDEX ix_dept ON oracle_dbms_metadata(department_id) TABLESPACE "CORE_DATA" LOGGING;
COMMENT ON COLUMN department.id IS 'Department identifier';
COMMENT ON COLUMN oracle_dbms_metadata.id IS 'Visit; identifier';
