--
-- PostgreSQL database dump
--

\restrict 7cQm2vYb0Zt

-- Dumped from database version 17.6
-- Dumped by pg_dump version 17.6

SET statement_timeout = 0;
SET lock_timeout = 0;
SET client_encoding = 'UTF8';
SET standard_conforming_strings = on;
SELECT pg_catalog.set_config('search_path', '', false);
SET row_security = off;

--
-- Name: pgcrypto; Type: EXTENSION; Schema: -; Owner: -
--

CREATE EXTENSION IF NOT EXISTS pgcrypto WITH SCHEMA public;


--
-- Name: EXTENSION pgcrypto; Type: COMMENT; Schema: -; Owner: 
--

COMMENT ON EXTENSION pgcrypto IS 'cryptographic functions';


--
-- Name: customer_status; Type: TYPE; Schema: public; Owner: app
--

CREATE TYPE public.customer_status AS ENUM (
    'active',
    'closed'
);


ALTER TYPE public.customer_status OWNER TO app;

--
-- Name: touch_customer(); Type: FUNCTION; Schema: public; Owner: app
--

CREATE FUNCTION public.touch_customer() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
BEGIN
    NEW.updated_at := now();
    RETURN NEW;
END;
$$;


ALTER FUNCTION public.touch_customer() OWNER TO app;

SET default_tablespace = '';

SET default_table_access_method = heap;

--
-- Name: customer; Type: TABLE; Schema: public; Owner: app
--

CREATE TABLE public.customer (
    id integer NOT NULL,
    email character varying(255) NOT NULL,
    birth_date date,
    updated_at timestamp without time zone,
    CONSTRAINT customer_email_check CHECK ((email <> ''))
);


ALTER TABLE public.customer OWNER TO app;

--
-- Name: TABLE customer; Type: COMMENT; Schema: public; Owner: app
--

COMMENT ON TABLE public.customer IS 'Customers; one row each';


--
-- Name: COLUMN customer.email; Type: COMMENT; Schema: public; Owner: app
--

COMMENT ON COLUMN public.customer.email IS 'Login address';


--
-- Name: active_customer; Type: VIEW; Schema: public; Owner: app
--

CREATE VIEW public.active_customer AS
 SELECT id,
    email
   FROM public.customer
  WHERE (updated_at IS NOT NULL);


ALTER VIEW public.active_customer OWNER TO app;

--
-- Name: customer_id_seq; Type: SEQUENCE; Schema: public; Owner: app
--

CREATE SEQUENCE public.customer_id_seq
    AS integer
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


ALTER SEQUENCE public.customer_id_seq OWNER TO app;

--
-- Name: customer_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: app
--

ALTER SEQUENCE public.customer_id_seq OWNED BY public.customer.id;


--
-- Name: purchase; Type: TABLE; Schema: public; Owner: app
--

CREATE TABLE public.purchase (
    id integer NOT NULL,
    customer_id integer NOT NULL,
    amount numeric(10,2)
);


ALTER TABLE public.purchase OWNER TO app;

--
-- Name: customer id; Type: DEFAULT; Schema: public; Owner: app
--

ALTER TABLE ONLY public.customer ALTER COLUMN id SET DEFAULT nextval('public.customer_id_seq'::regclass);


--
-- Data for Name: customer; Type: TABLE DATA; Schema: public; Owner: app
--

COPY public.customer (id, email, birth_date, updated_at) FROM stdin;
1	o'neil@example.org	1980-01-31	\N
2	semi;colon@example.org	\N	2026-01-01 10:00:00
\.


--
-- Name: customer_id_seq; Type: SEQUENCE SET; Schema: public; Owner: app
--

SELECT pg_catalog.setval('public.customer_id_seq', 2, true);


--
-- Name: customer customer_pkey; Type: CONSTRAINT; Schema: public; Owner: app
--

ALTER TABLE ONLY public.customer
    ADD CONSTRAINT customer_pkey PRIMARY KEY (id);


--
-- Name: purchase purchase_pkey; Type: CONSTRAINT; Schema: public; Owner: app
--

ALTER TABLE ONLY public.purchase
    ADD CONSTRAINT purchase_pkey PRIMARY KEY (id);


--
-- Name: customer_email_key; Type: INDEX; Schema: public; Owner: app
--

CREATE UNIQUE INDEX customer_email_key ON public.customer USING btree (email);


--
-- Name: customer_lower_email_key; Type: INDEX; Schema: public; Owner: app
--

CREATE UNIQUE INDEX customer_lower_email_key ON public.customer USING btree (lower((email)::text)) WHERE (birth_date IS NOT NULL);


--
-- Name: purchase_customer_id_idx; Type: INDEX; Schema: public; Owner: app
--

CREATE INDEX purchase_customer_id_idx ON public.purchase USING btree (customer_id);


--
-- Name: customer customer_touch; Type: TRIGGER; Schema: public; Owner: app
--

CREATE TRIGGER customer_touch BEFORE UPDATE ON public.customer FOR EACH ROW EXECUTE FUNCTION public.touch_customer();


--
-- Name: purchase purchase_customer_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: app
--

ALTER TABLE ONLY public.purchase
    ADD CONSTRAINT purchase_customer_id_fkey FOREIGN KEY (customer_id) REFERENCES public.customer(id);


--
-- Name: TABLE customer; Type: ACL; Schema: public; Owner: app
--

GRANT SELECT ON TABLE public.customer TO reader;


--
-- Name: DEFAULT PRIVILEGES FOR TABLES; Type: DEFAULT ACL; Schema: public; Owner: app
--

ALTER DEFAULT PRIVILEGES FOR ROLE app IN SCHEMA public GRANT SELECT ON TABLES TO reader;


--
-- PostgreSQL database dump complete
--

\unrestrict 7cQm2vYb0Zt

