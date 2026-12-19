-- 车位性质和公区用途，仅在完善对应空间资料时填写。
ALTER TABLE public.pm_house
    ADD COLUMN IF NOT EXISTS parking_nature varchar(64),
    ADD COLUMN IF NOT EXISTS common_use varchar(128);
