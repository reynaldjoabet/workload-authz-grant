-- What an authorization server remembers about WAGs, shared by all its instances.

-- Every Agent accepted so far (sections 4 and 6.1). Each request updates its Agent's last_seen. The space left free on
-- each page (fillfactor) keeps the new version of the row there, so that the update need not write to the index.
CREATE TABLE known_agent (
  registration_id text NOT NULL,
  agent_id        text NOT NULL,
  first_seen      timestamptz NOT NULL,
  last_seen       timestamptz NOT NULL,
  nickname        text,
  PRIMARY KEY (registration_id, agent_id)
) WITH (fillfactor = 90);

-- The jti values used so far (section 9). A row past its accepted_until does nothing any more. Delete those rows with a
-- job outside the token endpoint, which repeats this statement until it deletes nothing:
--
--   DELETE FROM used_jwt_id WHERE ctid = ANY (ARRAY(
--     SELECT ctid FROM used_jwt_id
--     WHERE accepted_until <= now() - interval '1 hour'
--     ORDER BY accepted_until
--     LIMIT 1000
--     FOR UPDATE SKIP LOCKED
--   ));
--
-- The hour is for servers whose clock is behind the database's: they would accept a WAG again whose jti is deleted.
CREATE TABLE used_jwt_id (
  registration_id text NOT NULL,
  jti             text NOT NULL,
  accepted_until  timestamptz NOT NULL,
  PRIMARY KEY (registration_id, jti)
);
CREATE INDEX ON used_jwt_id (accepted_until);
