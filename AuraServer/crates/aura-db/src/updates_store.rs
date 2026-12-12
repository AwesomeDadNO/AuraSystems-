use crate::{Database, DbError, SystemUpdateRecord};
use rusqlite::{params, OptionalExtension};

impl Database {
    pub fn insert_system_update_record(&self, rec: &SystemUpdateRecord) -> Result<(), DbError> {
        let conn = self.lock_conn()?;
        conn.execute(
            "INSERT INTO system_update_records (
                id, version, channel, platform, arch, artifact_sha256,
                manifest_signature_valid, recovery_backup_id, status, notes, created_at, updated_at
             ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12)",
            params![
                rec.id,
                rec.version,
                rec.channel,
                rec.platform,
                rec.arch,
                rec.artifact_sha256,
                if rec.manifest_signature_valid {
                    1i64
                } else {
                    0i64
                },
                rec.recovery_backup_id,
                rec.status,
                rec.notes,
                rec.created_at,
                rec.updated_at,
            ],
        )?;
        Ok(())
    }

    pub fn update_system_update_status(
        &self,
        id: &str,
        status: &str,
        notes: &str,
    ) -> Result<bool, DbError> {
        let now = time::OffsetDateTime::now_utc().unix_timestamp();
        let conn = self.lock_conn()?;
        let n = conn.execute(
            "UPDATE system_update_records SET status = ?1, notes = ?2, updated_at = ?3 WHERE id = ?4",
            params![status, notes, now, id],
        )?;
        Ok(n > 0)
    }

    pub fn get_system_update_record(
        &self,
        id: &str,
    ) -> Result<Option<SystemUpdateRecord>, DbError> {
        let conn = self.lock_conn()?;
        conn.query_row(
            "SELECT id, version, channel, platform, arch, artifact_sha256,
                    manifest_signature_valid, recovery_backup_id, status, notes, created_at, updated_at
             FROM system_update_records WHERE id = ?1",
            params![id],
            |row| {
                Ok(SystemUpdateRecord {
                    id: row.get(0)?,
                    version: row.get(1)?,
                    channel: row.get(2)?,
                    platform: row.get(3)?,
                    arch: row.get(4)?,
                    artifact_sha256: row.get(5)?,
                    manifest_signature_valid: row.get::<_, i64>(6)? != 0,
                    recovery_backup_id: row.get(7)?,
                    status: row.get(8)?,
                    notes: row.get(9)?,
                    created_at: row.get(10)?,
                    updated_at: row.get(11)?,
                })
            },
        )
        .optional()
        .map_err(DbError::from)
    }

    pub fn list_system_update_records(&self) -> Result<Vec<SystemUpdateRecord>, DbError> {
        let conn = self.lock_conn()?;
        let mut stmt = conn.prepare(
            "SELECT id, version, channel, platform, arch, artifact_sha256,
                    manifest_signature_valid, recovery_backup_id, status, notes, created_at, updated_at
             FROM system_update_records ORDER BY created_at DESC LIMIT 30",
        )?;
        let rows = stmt.query_map([], |row| {
            Ok(SystemUpdateRecord {
                id: row.get(0)?,
                version: row.get(1)?,
                channel: row.get(2)?,
                platform: row.get(3)?,
                arch: row.get(4)?,
                artifact_sha256: row.get(5)?,
                manifest_signature_valid: row.get::<_, i64>(6)? != 0,
                recovery_backup_id: row.get(7)?,
                status: row.get(8)?,
                notes: row.get(9)?,
                created_at: row.get(10)?,
                updated_at: row.get(11)?,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }
}
