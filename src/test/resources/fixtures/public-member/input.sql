--
-- PostgreSQL database dump
--

CREATE TABLE public.club (
    id integer NOT NULL
);

CREATE TABLE public.member (
    id integer NOT NULL,
    club_id integer NOT NULL,
    number integer NOT NULL,
    email character varying(255),
    badge character varying(20),
    left_on date,
    CONSTRAINT member_number_check CHECK ((number > 0))
);

COMMENT ON SCHEMA public IS 'standard public schema';

ALTER TABLE ONLY public.club
    ADD CONSTRAINT club_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.member
    ADD CONSTRAINT member_badge_key UNIQUE (badge);

ALTER TABLE ONLY public.member
    ADD CONSTRAINT member_pkey PRIMARY KEY (id);

CREATE UNIQUE INDEX member_club_number_idx ON public.member USING btree (club_id, number DESC);

CREATE UNIQUE INDEX member_email_idx ON public.member USING btree (lower((email)::text));

CREATE UNIQUE INDEX member_active_idx ON public.member USING btree (email) WHERE (left_on IS NULL);

ALTER TABLE ONLY public.member
    ADD CONSTRAINT member_club_id_fkey FOREIGN KEY (club_id) REFERENCES public.club(id);

COMMENT ON CONSTRAINT member_number_check ON public.member IS 'Numbers start at 1';

COMMENT ON CONSTRAINT member_badge_key ON public.member IS 'A badge is never reused';

COMMENT ON CONSTRAINT member_pkey ON public.member IS 'Assigned at registration';

COMMENT ON CONSTRAINT member_club_id_fkey ON public.member IS 'Home club';

COMMENT ON INDEX public.member_email_idx IS 'Case-insensitive login';
