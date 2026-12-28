-- Active: 1796632008723@@127.0.0.1@5432@chagok@public
-- 사용하지 않는 wook_ 테이블 10개를 기존 chagok DB에서 삭제한다.
-- 보존: wook_analysis_result_v2, parking_zone_layout 및 나머지 업무·챗봇 테이블.
-- wook_zone_layout_v2도 삭제 대상이다. 현재 배치에 없는 구역은 먼저 복사한다.
-- 삭제 대상 테이블의 기존 행도 삭제된다. 대상 밖 의존 객체가 있으면 RESTRICT로 중단한다.
-- psql -v ON_ERROR_STOP=1 -f chagok_cleanup_wook.sql 로 명시적으로 실행한다.

SET client_encoding = 'UTF8';
BEGIN;
SET LOCAL search_path TO public;
SET LOCAL lock_timeout = '10s';
SET LOCAL statement_timeout = '60s';

DO $check_target$
BEGIN
    IF current_database() <> 'chagok' THEN
        RAISE EXCEPTION 'Connect to database chagok; current database is %', current_database();
    END IF;
END;
$check_target$;

CREATE TABLE IF NOT EXISTS public.parking_zone_layout (
    zone_id BIGINT PRIMARY KEY,
    reference_width INTEGER NOT NULL,
    reference_height INTEGER NOT NULL,
    seats_json TEXT NOT NULL,
    updated_at TIMESTAMP(6) WITHOUT TIME ZONE NOT NULL,
    CONSTRAINT fk_parking_zone_layout_zone FOREIGN KEY (zone_id) REFERENCES public.parking_zone (zone_id)
        ON DELETE CASCADE
);

-- 예전 배치 테이블이 남아 있을 때만 현재 테이블에 없는 구역을 옮긴다.
-- 현재 parking_zone_layout의 좌표는 덮어쓰지 않는다.
DO $copy_legacy_layout$
BEGIN
    IF to_regclass('public.wook_zone_layout_v2') IS NOT NULL THEN
        LOCK TABLE public.wook_zone_layout_v2 IN ACCESS EXCLUSIVE MODE;
        INSERT INTO public.parking_zone_layout
            (zone_id, reference_width, reference_height, seats_json, updated_at)
        SELECT zone_id, reference_width, reference_height, seats_json, updated_at
        FROM public.wook_zone_layout_v2
        ON CONFLICT (zone_id) DO NOTHING;
    END IF;
END;
$copy_legacy_layout$;

-- 삭제 대상끼리의 외래키 의존성은 한 DROP 문으로 함께 정리한다.
DROP TABLE IF EXISTS
    public.wook_notice_delivery,
    public.wook_notice_send_job,
    public.wook_notice_recipient_set,
    public.wook_exit_apply_log,
    public.wook_exit_session,
    public.wook_analysis_video_export,
    public.wook_seat_photo_analysis,
    public.wook_parking_audit,
    public.wook_parking_idempotency,
    public.wook_zone_layout_v2
RESTRICT;

COMMIT;

-- 적용 후 남은 wook_ 테이블 확인: wook_analysis_result_v2만 남는 것이 목표다.
SELECT schemaname, tablename
FROM pg_catalog.pg_tables
WHERE schemaname = 'public'
  AND left(tablename, 5) = 'wook_'
ORDER BY tablename;
