package org.dbacenso.field.data.local.db

import androidx.room.Database
import androidx.room.RoomDatabase
import org.dbacenso.field.data.local.dao.ObservationDao
import org.dbacenso.field.data.local.dao.PackageDao
import org.dbacenso.field.data.local.dao.SessionDao
import org.dbacenso.field.data.local.dao.TrackPointDao
import org.dbacenso.field.data.local.entity.MapBundleEntity
import org.dbacenso.field.data.local.entity.ObservationEntity
import org.dbacenso.field.data.local.entity.SurveyPackageEntity
import org.dbacenso.field.data.local.entity.SurveySessionEntity
import org.dbacenso.field.data.local.entity.SurveyTemplateEntity
import org.dbacenso.field.data.local.entity.TrackPointEntity

@Database(
    entities = [
        SurveyTemplateEntity::class,
        MapBundleEntity::class,
        SurveyPackageEntity::class,
        SurveySessionEntity::class,
        ObservationEntity::class,
        TrackPointEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class DbaCensoDatabase : RoomDatabase() {
    abstract fun packageDao(): PackageDao
    abstract fun sessionDao(): SessionDao
    abstract fun observationDao(): ObservationDao
    abstract fun trackPointDao(): TrackPointDao
}
