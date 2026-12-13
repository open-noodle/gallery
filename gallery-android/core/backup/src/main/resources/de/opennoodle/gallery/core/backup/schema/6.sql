-- How often a job was stopped long into sending this version. Android stops a job after about ten minutes,
-- no upload resumes, and a large video began again in every job: after two of them only a run that may take long sends it.
ALTER TABLE attempt ADD COLUMN cuts INTEGER NOT NULL DEFAULT 0;

-- When backup was last turned on: with nothing ever whole, "nothing backed up for days" counts from it, and
-- not from a sign-in long before.
ALTER TABLE account ADD COLUMN on_at INTEGER;
