-- Which vision model (and prompt revision) produced a fabric's visual attributes; NULL = mill metadata only.
-- Enabling or switching the VLM makes every fabric count as changed on its next sync, as image models do.
ALTER TABLE fabrics ADD COLUMN enrichment_version text;
