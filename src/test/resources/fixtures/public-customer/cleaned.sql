CREATE TABLE public.customer (
    id INT NOT NULL,
    email VARCHAR(255) NOT NULL,
    birth_date DATE,
    updated_at TIMESTAMP,
    CONSTRAINT customer_email_check CHECK ((email <> '')),
    CONSTRAINT customer_pkey PRIMARY KEY (id)
);
COMMENT ON TABLE public.customer IS 'Customers; one row each';
COMMENT ON COLUMN public.customer.email IS 'Login address';
CREATE TABLE public.purchase (
    id INT NOT NULL,
    customer_id INT NOT NULL,
    amount NUMERIC(10, 2),
    CONSTRAINT purchase_pkey PRIMARY KEY (id),
    CONSTRAINT purchase_customer_id_fkey FOREIGN KEY (customer_id) REFERENCES public.customer(id)
);
