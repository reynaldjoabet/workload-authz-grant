-- What an authorization server remembers about WAGs, shared by all its instances.

-- Every Agent accepted so far (sections 4 and 6.1).
CREATE TABLE known_agent (
  registration_id text NOT NULL,
  agent_id        text NOT NULL,
  first_seen      timestamptz NOT NULL,
  last_seen       timestamptz NOT NULL,
  nickname        text,
  PRIMARY KEY (registration_id, agent_id)
);

-- The jti values used so far (section 9). A row past its accepted_until does nothing any more. Delete those rows from
-- time to time, with a job outside the token endpoint: DELETE FROM used_jwt_id WHERE accepted_until <= now()
CREATE TABLE used_jwt_id (
  registration_id text NOT NULL,
  jti             text NOT NULL,
  accepted_until  timestamptz NOT NULL,
  PRIMARY KEY (registration_id, jti)
);
CREATE INDEX ON used_jwt_id (accepted_until);
