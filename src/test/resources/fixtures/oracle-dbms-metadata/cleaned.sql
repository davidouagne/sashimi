CREATE TABLE department (id INT NOT NULL, PRIMARY KEY (id));
CREATE TABLE oracle_dbms_metadata (
    id INT NOT NULL,
    department_id INT,
    CONSTRAINT pk_visit PRIMARY KEY (id),
    CONSTRAINT fk_dept FOREIGN KEY (department_id) REFERENCES department(id) ON DELETE SET NULL
);
CREATE INDEX ix_dept ON oracle_dbms_metadata(department_id);
COMMENT ON COLUMN department.id IS 'Department identifier';
COMMENT ON COLUMN oracle_dbms_metadata.id IS 'Visit; identifier';
