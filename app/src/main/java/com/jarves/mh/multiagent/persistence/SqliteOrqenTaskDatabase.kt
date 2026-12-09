package com.jarves.mh.multiagent.persistence

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.jarves.mh.multiagent.intelligence.*
import org.json.JSONArray
import org.json.JSONObject

/**
 * Production Android SQLite database for ORQEN's durable autonomous task engine.
 *
 * Features:
 * - Write-Ahead Logging (WAL) for crash durability and concurrent UI reads
 * - Foreign keys enabled (`PRAGMA foreign_keys = ON`)
 * - Versioned non-destructive migrations (`v1 -> v2`)
 * - Composite indexes on hot recovery and listing queries
 * - Transaction-safe mutations and `PRAGMA integrity_check`
 */
class OrqenTaskDatabaseHelper(
    context: Context,
    dbName: String = DATABASE_NAME,
) : SQLiteOpenHelper(context.applicationContext, dbName, null, DATABASE_VERSION) {

    init {
        runCatching { setWriteAheadLoggingEnabled(true) }
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        if (!db.isReadOnly) {
            runCatching { db.setForeignKeyConstraintsEnabled(true) }
            runCatching { db.enableWriteAheadLogging() }
            runCatching { db.rawQuery("PRAGMA busy_timeout = 10000", null).close() }
            runCatching { db.rawQuery("PRAGMA synchronous = NORMAL", null).close() }
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        createV1Schema(db)
        migrateV1ToV2(db)
        migrateV2ToV3(db)
        migrateV3ToV4(db)
        migrateV5ToV6(db)
        migrateV6ToV7(db)
        migrateV7ToV8(db)
        migrateV8ToV9(db)
        migrateV9ToV10(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            migrateV1ToV2(db)
        }
        if (oldVersion < 3) {
            migrateV2ToV3(db)
        }
        if (oldVersion < 4) {
            migrateV3ToV4(db)
        }
        if (oldVersion < 5) {
            // Non-destructive v4 -> v5: ensures owner_approvals table exists
            migrateV3ToV4(db)
        }
        if (oldVersion < 6) {
            // Non-destructive v5 -> v6: ensures agent_profiles.preferred_tools_json exists (P0 crash hotfix)
            migrateV5ToV6(db)
        }
        if (oldVersion < 7) {
            // Non-destructive v6 -> v7: MCP servers, tools, agent permissions, grants & audit log
            migrateV6ToV7(db)
        }
        if (oldVersion < 8) {
            // Non-destructive v7 -> v8: agent_delegations.priority fix, plan tracking,
            // agent_sessions, verification_evidence, chat_drafts, and project metadata
            migrateV7ToV8(db)
        }
        if (oldVersion < 9) {
            // Non-destructive v8 -> v9: Developer Intelligence & Persistent Experience tables
            migrateV8ToV9(db)
        }
        if (oldVersion < 10) migrateV9ToV10(db)
    }

    private fun migrateV9ToV10(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE task_steps ADD COLUMN test_command TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE verification_evidence ADD COLUMN source_revision TEXT")
        db.execSQL("ALTER TABLE verification_evidence ADD COLUMN run_id TEXT")
        db.execSQL("ALTER TABLE verification_evidence ADD COLUMN github_repository TEXT")
    }

    private fun createV1Schema(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS projects (
                project_id TEXT PRIMARY KEY,
                project_name TEXT NOT NULL,
                workspace_path TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                project_memory TEXT NOT NULL DEFAULT '',
                active_task_ids TEXT NOT NULL DEFAULT '[]'
            )
            """.trimIndent(),
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS conversations (
                conversation_id TEXT PRIMARY KEY,
                project_id TEXT NOT NULL,
                title TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                context_summary TEXT NOT NULL DEFAULT '',
                linked_task_ids TEXT NOT NULL DEFAULT '[]',
                active_agent_id TEXT,
                archived INTEGER NOT NULL DEFAULT 0,
                FOREIGN KEY(project_id) REFERENCES projects(project_id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_conversations_project ON conversations(project_id, archived, updated_at)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS conversation_messages (
                message_id TEXT PRIMARY KEY,
                conversation_id TEXT NOT NULL,
                project_id TEXT NOT NULL,
                sender_id TEXT NOT NULL,
                sender_name TEXT NOT NULL,
                is_user INTEGER NOT NULL,
                content TEXT NOT NULL,
                related_task_id TEXT,
                timestamp INTEGER NOT NULL,
                FOREIGN KEY(conversation_id) REFERENCES conversations(conversation_id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_conv_messages_conv_ts ON conversation_messages(conversation_id, timestamp)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS tasks (
                task_id TEXT PRIMARY KEY,
                project_id TEXT NOT NULL,
                title TEXT NOT NULL,
                description TEXT NOT NULL,
                status TEXT NOT NULL,
                priority INTEGER NOT NULL DEFAULT 1,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                started_at INTEGER,
                completed_at INTEGER,
                owner_stop_requested INTEGER NOT NULL DEFAULT 0,
                pause_requested INTEGER NOT NULL DEFAULT 0,
                current_step_id TEXT,
                execution_mode TEXT NOT NULL DEFAULT 'LOCAL_ANDROID',
                retry_count INTEGER NOT NULL DEFAULT 0,
                last_error TEXT,
                budget_json TEXT NOT NULL DEFAULT '{}',
                criteria_json TEXT NOT NULL DEFAULT '{}',
                total_input_tokens INTEGER NOT NULL DEFAULT 0,
                total_output_tokens INTEGER NOT NULL DEFAULT 0,
                actual_cost_usd REAL NOT NULL DEFAULT 0.0,
                task_memory TEXT NOT NULL DEFAULT '',
                FOREIGN KEY(project_id) REFERENCES projects(project_id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tasks_project_status ON tasks(project_id, status, updated_at)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS task_steps (
                step_id TEXT PRIMARY KEY,
                task_id TEXT NOT NULL,
                sequence_number INTEGER NOT NULL,
                title TEXT NOT NULL,
                description TEXT NOT NULL,
                assigned_agent_id TEXT NOT NULL,
                status TEXT NOT NULL,
                dependencies_json TEXT NOT NULL DEFAULT '[]',
                input_context TEXT NOT NULL DEFAULT '',
                output_summary TEXT NOT NULL DEFAULT '',
                target_files_json TEXT NOT NULL DEFAULT '[]',
                requires_review INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL,
                started_at INTEGER,
                completed_at INTEGER,
                checkpoint_id TEXT,
                retry_count INTEGER NOT NULL DEFAULT 0,
                idempotency_key TEXT NOT NULL,
                FOREIGN KEY(task_id) REFERENCES tasks(task_id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_steps_task_seq ON task_steps(task_id, sequence_number)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS agent_executions (
                execution_id TEXT PRIMARY KEY,
                task_id TEXT NOT NULL,
                step_id TEXT NOT NULL,
                agent_id TEXT NOT NULL,
                provider_id TEXT NOT NULL,
                model_id TEXT NOT NULL,
                request_id TEXT NOT NULL,
                execution_status TEXT NOT NULL,
                started_at INTEGER NOT NULL,
                completed_at INTEGER,
                error_type TEXT,
                error_message TEXT,
                input_tokens INTEGER NOT NULL DEFAULT 0,
                output_tokens INTEGER NOT NULL DEFAULT 0,
                estimated_cost_usd REAL NOT NULL DEFAULT 0.0,
                process_pid INTEGER,
                FOREIGN KEY(task_id) REFERENCES tasks(task_id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_executions_task_step ON agent_executions(task_id, step_id, started_at)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS checkpoints (
                checkpoint_id TEXT PRIMARY KEY,
                task_id TEXT NOT NULL,
                step_id TEXT NOT NULL,
                workspace_snapshot_json TEXT NOT NULL DEFAULT '{}',
                modified_files_json TEXT NOT NULL DEFAULT '[]',
                git_commit_sha TEXT,
                context_summary TEXT NOT NULL DEFAULT '',
                timestamp INTEGER NOT NULL,
                FOREIGN KEY(task_id) REFERENCES tasks(task_id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_checkpoints_task_ts ON checkpoints(task_id, timestamp)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS agent_messages (
                message_id TEXT PRIMARY KEY,
                task_id TEXT NOT NULL,
                from_agent_id TEXT NOT NULL,
                to_agent_id TEXT NOT NULL,
                message_type TEXT NOT NULL,
                content TEXT NOT NULL,
                related_step_id TEXT,
                timestamp INTEGER NOT NULL,
                FOREIGN KEY(task_id) REFERENCES tasks(task_id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_agent_messages_task_ts ON agent_messages(task_id, timestamp)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS task_events (
                event_id TEXT PRIMARY KEY,
                task_id TEXT NOT NULL,
                event_type TEXT NOT NULL,
                event_payload TEXT NOT NULL,
                timestamp INTEGER NOT NULL,
                FOREIGN KEY(task_id) REFERENCES tasks(task_id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_task_events_task_ts ON task_events(task_id, timestamp)")
    }

    private fun migrateV1ToV2(db: SQLiteDatabase) {
        // Non-destructive v1 -> v2 migration: add lease/heartbeat columns and idempotency ledger
        val existingCols = mutableSetOf<String>()
        db.rawQuery("PRAGMA table_info(tasks)", null).use { c ->
            val nameIdx = c.getColumnIndex("name")
            while (c.moveToNext()) {
                if (nameIdx >= 0) existingCols.add(c.getString(nameIdx))
            }
        }
        if ("execution_lease_owner" !in existingCols) {
            db.execSQL("ALTER TABLE tasks ADD COLUMN execution_lease_owner TEXT")
        }
        if ("last_heartbeat_at" !in existingCols) {
            db.execSQL("ALTER TABLE tasks ADD COLUMN last_heartbeat_at INTEGER NOT NULL DEFAULT 0")
        }
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS idempotency_records (
                idempotency_key TEXT PRIMARY KEY,
                task_id TEXT NOT NULL,
                step_id TEXT NOT NULL,
                operation_type TEXT NOT NULL,
                result_summary TEXT NOT NULL,
                completed_at INTEGER NOT NULL,
                FOREIGN KEY(task_id) REFERENCES tasks(task_id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_idempotency_task ON idempotency_records(task_id, step_id)")
    }

    private fun migrateV2ToV3(db: SQLiteDatabase) {
        // Non-destructive v2 -> v3 migration:
        // 1. Many-to-many Task <-> Conversation cross-ref table (deleting conversation never deletes tasks)
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS task_conversation_cross_ref (
                task_id TEXT NOT NULL,
                conversation_id TEXT NOT NULL,
                linked_at INTEGER NOT NULL,
                linked_by TEXT NOT NULL DEFAULT 'owner',
                relationship_type TEXT NOT NULL DEFAULT 'ATTACHED',
                PRIMARY KEY(task_id, conversation_id),
                FOREIGN KEY(task_id) REFERENCES tasks(task_id) ON DELETE CASCADE,
                FOREIGN KEY(conversation_id) REFERENCES conversations(conversation_id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_cross_ref_conv ON task_conversation_cross_ref(conversation_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_cross_ref_task ON task_conversation_cross_ref(task_id)")

        // 2. Idempotent legacy migration markers table
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS migration_markers (
                marker_key TEXT PRIMARY KEY,
                details TEXT NOT NULL DEFAULT '',
                completed_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )

        // 3. Extend checkpoints with checkpoint_type, workspace_path, is_valid
        val chkCols = tableColumns(db, "checkpoints")
        if ("checkpoint_type" !in chkCols) {
            db.execSQL("ALTER TABLE checkpoints ADD COLUMN checkpoint_type TEXT NOT NULL DEFAULT 'STEP_SNAPSHOT'")
        }
        if ("workspace_path" !in chkCols) {
            db.execSQL("ALTER TABLE checkpoints ADD COLUMN workspace_path TEXT")
        }
        if ("is_valid" !in chkCols) {
            db.execSQL("ALTER TABLE checkpoints ADD COLUMN is_valid INTEGER NOT NULL DEFAULT 1")
        }

        // 4. Extend task_events with step_id & monotonic sequence_number
        val evtCols = tableColumns(db, "task_events")
        if ("step_id" !in evtCols) {
            db.execSQL("ALTER TABLE task_events ADD COLUMN step_id TEXT")
        }
        if ("sequence_number" !in evtCols) {
            db.execSQL("ALTER TABLE task_events ADD COLUMN sequence_number INTEGER NOT NULL DEFAULT 0")
        }
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_task_events_seq ON task_events(task_id, sequence_number, timestamp)")
    }

    private fun tableColumns(db: SQLiteDatabase, table: String): Set<String> {
        val cols = mutableSetOf<String>()
        db.rawQuery("PRAGMA table_info($table)", null).use { c ->
            val idx = c.getColumnIndex("name")
            while (c.moveToNext()) {
                if (idx >= 0) cols.add(c.getString(idx))
            }
        }
        return cols
    }

    private fun migrateV3ToV4(db: SQLiteDatabase) {
        // Non-destructive v3 -> v4 migration: Multi-Agent Collaboration tables
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS agent_profiles (
                agent_id TEXT PRIMARY KEY,
                display_name TEXT NOT NULL,
                description TEXT,
                role TEXT NOT NULL,
                provider_id TEXT NOT NULL,
                model_id TEXT NOT NULL,
                runtime_type TEXT NOT NULL DEFAULT 'API',
                system_instructions TEXT,
                capabilities_json TEXT NOT NULL DEFAULT '[]',
                preferred_tools_json TEXT NOT NULL DEFAULT '[]',
                priority INTEGER NOT NULL DEFAULT 1,
                is_enabled INTEGER NOT NULL DEFAULT 1,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS agent_teams (
                team_id TEXT PRIMARY KEY,
                project_id TEXT NOT NULL,
                team_name TEXT NOT NULL,
                strategy TEXT NOT NULL DEFAULT 'HIERARCHICAL',
                max_concurrent_agents INTEGER NOT NULL DEFAULT 2,
                max_delegation_depth INTEGER NOT NULL DEFAULT 3,
                require_independent_review INTEGER NOT NULL DEFAULT 1,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                FOREIGN KEY(project_id) REFERENCES projects(project_id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS agent_team_members (
                team_id TEXT NOT NULL,
                agent_id TEXT NOT NULL,
                assigned_role TEXT NOT NULL,
                priority INTEGER NOT NULL DEFAULT 1,
                is_active INTEGER NOT NULL DEFAULT 1,
                PRIMARY KEY(team_id, agent_id),
                FOREIGN KEY(team_id) REFERENCES agent_teams(team_id) ON DELETE CASCADE,
                FOREIGN KEY(agent_id) REFERENCES agent_profiles(agent_id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS agent_delegations (
                delegation_id TEXT PRIMARY KEY,
                task_id TEXT NOT NULL,
                project_id TEXT NOT NULL,
                parent_step_id TEXT NOT NULL,
                delegating_agent_id TEXT NOT NULL,
                assigned_agent_id TEXT NOT NULL,
                objective TEXT NOT NULL,
                required_capabilities_json TEXT NOT NULL DEFAULT '[]',
                depth INTEGER NOT NULL DEFAULT 1,
                correlation_id TEXT NOT NULL,
                status TEXT NOT NULL,
                result_summary TEXT,
                created_at INTEGER NOT NULL,
                completed_at INTEGER,
                FOREIGN KEY(task_id) REFERENCES tasks(task_id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_delegations_task ON agent_delegations(task_id, status)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS agent_reviews (
                review_id TEXT PRIMARY KEY,
                task_id TEXT NOT NULL,
                reviewer_agent_id TEXT NOT NULL,
                implementing_agent_id TEXT NOT NULL,
                reviewed_execution_id TEXT NOT NULL,
                reviewed_step_id TEXT NOT NULL,
                outcome TEXT NOT NULL,
                findings_json TEXT NOT NULL DEFAULT '[]',
                severity TEXT NOT NULL DEFAULT 'INFO',
                created_at INTEGER NOT NULL,
                FOREIGN KEY(task_id) REFERENCES tasks(task_id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_reviews_task_step ON agent_reviews(task_id, reviewed_step_id)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS agent_decisions (
                decision_id TEXT PRIMARY KEY,
                task_id TEXT NOT NULL,
                topic TEXT NOT NULL,
                proposals_json TEXT NOT NULL DEFAULT '[]',
                outcome TEXT NOT NULL,
                rationale TEXT NOT NULL,
                requires_owner_approval INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL,
                FOREIGN KEY(task_id) REFERENCES tasks(task_id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS agent_file_locks (
                lock_id TEXT PRIMARY KEY,
                project_id TEXT NOT NULL,
                task_id TEXT NOT NULL,
                file_path TEXT NOT NULL,
                agent_id TEXT NOT NULL,
                execution_id TEXT NOT NULL,
                acquired_at INTEGER NOT NULL,
                expires_at INTEGER NOT NULL,
                lock_status TEXT NOT NULL DEFAULT 'ACTIVE',
                FOREIGN KEY(project_id) REFERENCES projects(project_id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_file_locks_proj_path ON agent_file_locks(project_id, file_path, lock_status)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS owner_approvals (
                approval_id TEXT PRIMARY KEY,
                task_id TEXT NOT NULL,
                project_id TEXT NOT NULL,
                requested_by_agent_id TEXT NOT NULL,
                action_title TEXT NOT NULL,
                reason TEXT NOT NULL,
                impact TEXT NOT NULL,
                affected_resources_json TEXT NOT NULL DEFAULT '[]',
                risk_level TEXT NOT NULL DEFAULT 'HIGH',
                alternatives_json TEXT NOT NULL DEFAULT '[]',
                status TEXT NOT NULL DEFAULT 'PENDING',
                created_at INTEGER NOT NULL,
                resolved_at INTEGER,
                FOREIGN KEY(task_id) REFERENCES tasks(task_id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_owner_approvals_task ON owner_approvals(task_id, status)")
    }

    private fun migrateV5ToV6(db: SQLiteDatabase) {
        val profCols = tableColumns(db, "agent_profiles")
        if ("preferred_tools_json" !in profCols) {
            db.execSQL("ALTER TABLE agent_profiles ADD COLUMN preferred_tools_json TEXT NOT NULL DEFAULT '[]'")
        }
    }

    private fun migrateV6ToV7(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS mcp_servers (
                server_id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                description TEXT NOT NULL DEFAULT '',
                transport_type TEXT NOT NULL,
                command TEXT NOT NULL DEFAULT '',
                args_json TEXT NOT NULL DEFAULT '[]',
                env_json TEXT NOT NULL DEFAULT '{}',
                secret_env_keys_json TEXT NOT NULL DEFAULT '[]',
                working_directory TEXT NOT NULL DEFAULT '',
                remote_url TEXT NOT NULL DEFAULT '',
                headers_json TEXT NOT NULL DEFAULT '{}',
                secret_header_keys_json TEXT NOT NULL DEFAULT '[]',
                auth_type TEXT NOT NULL DEFAULT 'NONE',
                auth_header_name TEXT NOT NULL DEFAULT 'Authorization',
                enabled INTEGER NOT NULL DEFAULT 1,
                scope TEXT NOT NULL DEFAULT 'GLOBAL',
                workspace_id TEXT,
                default_tool_policy TEXT NOT NULL DEFAULT 'ASK',
                connection_timeout_ms INTEGER NOT NULL DEFAULT 20000,
                request_timeout_ms INTEGER NOT NULL DEFAULT 45000,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS mcp_tools (
                namespaced_tool_id TEXT PRIMARY KEY,
                server_id TEXT NOT NULL,
                server_name TEXT NOT NULL,
                raw_tool_name TEXT NOT NULL,
                description TEXT NOT NULL DEFAULT '',
                input_schema_json TEXT NOT NULL DEFAULT '{}',
                required_permission_level TEXT NOT NULL DEFAULT 'READ',
                policy TEXT NOT NULL DEFAULT 'ASK',
                is_high_risk INTEGER NOT NULL DEFAULT 0,
                available INTEGER NOT NULL DEFAULT 1,
                discovered_at INTEGER NOT NULL,
                FOREIGN KEY(server_id) REFERENCES mcp_servers(server_id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_mcp_tools_server ON mcp_tools(server_id)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS mcp_agent_permissions (
                permission_id TEXT PRIMARY KEY,
                agent_id TEXT NOT NULL,
                server_id TEXT NOT NULL,
                max_level TEXT NOT NULL DEFAULT 'READ',
                allowed_tools_json TEXT NOT NULL DEFAULT '[]',
                denied_tools_json TEXT NOT NULL DEFAULT '[]',
                allow_dynamic_request INTEGER NOT NULL DEFAULT 1,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_mcp_agent_perm_unique ON mcp_agent_permissions(agent_id, server_id)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS mcp_permission_requests (
                request_id TEXT PRIMARY KEY,
                requester_agent_id TEXT NOT NULL,
                assigned_role TEXT NOT NULL,
                task_id TEXT,
                workspace_id TEXT,
                mcp_server_id TEXT NOT NULL,
                tool_id TEXT NOT NULL,
                requested_action TEXT NOT NULL,
                requested_level TEXT NOT NULL,
                resource_scope TEXT NOT NULL DEFAULT '',
                justification TEXT NOT NULL DEFAULT '',
                requested_duration_ms INTEGER NOT NULL DEFAULT 1800000,
                status TEXT NOT NULL DEFAULT 'PENDING',
                decision_reason TEXT,
                created_at INTEGER NOT NULL,
                resolved_at INTEGER
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS mcp_permission_grants (
                grant_id TEXT PRIMARY KEY,
                request_id TEXT,
                agent_id TEXT NOT NULL,
                granted_by TEXT NOT NULL,
                mcp_server_id TEXT NOT NULL,
                tool_id TEXT,
                granted_level TEXT NOT NULL,
                scope_type TEXT NOT NULL,
                task_id TEXT,
                workspace_id TEXT,
                resource_scope TEXT NOT NULL DEFAULT '',
                can_delegate_further INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL,
                expires_at INTEGER NOT NULL,
                revoked_at INTEGER,
                revoke_reason TEXT
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_mcp_grants_agent ON mcp_permission_grants(agent_id, mcp_server_id)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS mcp_permission_audit (
                event_id TEXT PRIMARY KEY,
                request_id TEXT,
                requesting_agent_id TEXT NOT NULL,
                supervisor_id TEXT NOT NULL,
                tool_id TEXT NOT NULL,
                mcp_server_id TEXT NOT NULL,
                requested_permission TEXT NOT NULL,
                granted_permission TEXT NOT NULL,
                decision TEXT NOT NULL,
                decision_reason TEXT NOT NULL,
                resource_scope TEXT NOT NULL DEFAULT '',
                task_id TEXT,
                timestamp_ms INTEGER NOT NULL,
                expiration_ms INTEGER,
                revocation_timestamp_ms INTEGER
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_mcp_audit_ts ON mcp_permission_audit(timestamp_ms DESC)")
    }

    private fun migrateV7ToV8(db: SQLiteDatabase) {
        // 1. Fix runtime schema mismatch: ensure agent_delegations.priority exists
        val delCols = tableColumns(db, "agent_delegations")
        if ("priority" !in delCols) {
            db.execSQL("ALTER TABLE agent_delegations ADD COLUMN priority INTEGER NOT NULL DEFAULT 1")
        }

        // 2. Extend projects with workspace_kind, project_type, icon_id, custom_icon_ref
        val projCols = tableColumns(db, "projects")
        if ("workspace_kind" !in projCols) {
            db.execSQL("ALTER TABLE projects ADD COLUMN workspace_kind TEXT NOT NULL DEFAULT 'APP_PROJECT'")
        }
        if ("project_type" !in projCols) {
            db.execSQL("ALTER TABLE projects ADD COLUMN project_type TEXT NOT NULL DEFAULT 'ANDROID'")
        }
        if ("icon_id" !in projCols) {
            db.execSQL("ALTER TABLE projects ADD COLUMN icon_id TEXT NOT NULL DEFAULT 'android'")
        }
        if ("custom_icon_ref" !in projCols) {
            db.execSQL("ALTER TABLE projects ADD COLUMN custom_icon_ref TEXT")
        }

        // 3. Extend tasks with plan_id, plan_version, current_part_id
        val taskCols = tableColumns(db, "tasks")
        if ("plan_id" !in taskCols) {
            db.execSQL("ALTER TABLE tasks ADD COLUMN plan_id TEXT")
        }
        if ("plan_version" !in taskCols) {
            db.execSQL("ALTER TABLE tasks ADD COLUMN plan_version INTEGER NOT NULL DEFAULT 1")
        }
        if ("current_part_id" !in taskCols) {
            db.execSQL("ALTER TABLE tasks ADD COLUMN current_part_id TEXT")
        }

        // 4. Extend task_steps with part_id
        val stepCols = tableColumns(db, "task_steps")
        if ("part_id" !in stepCols) {
            db.execSQL("ALTER TABLE task_steps ADD COLUMN part_id TEXT")
        }

        // 5. Durable per-agent isolated execution sessions
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS agent_sessions (
                session_id TEXT PRIMARY KEY,
                agent_id TEXT NOT NULL,
                project_id TEXT NOT NULL,
                task_id TEXT,
                assignment_id TEXT,
                provider_id TEXT NOT NULL DEFAULT '',
                model_id TEXT NOT NULL DEFAULT '',
                native_conversation_id TEXT,
                status TEXT NOT NULL DEFAULT 'ACTIVE',
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_agent_sessions_lookup ON agent_sessions(agent_id, project_id, status)")

        // 6. Durable verification evidence (tests, builds, independent reviews)
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS verification_evidence (
                evidence_id TEXT PRIMARY KEY,
                task_id TEXT NOT NULL,
                part_id TEXT,
                step_id TEXT NOT NULL,
                evidence_type TEXT NOT NULL,
                command TEXT NOT NULL DEFAULT '',
                working_dir TEXT NOT NULL DEFAULT '',
                exit_code INTEGER,
                stdout TEXT NOT NULL DEFAULT '',
                stderr TEXT NOT NULL DEFAULT '',
                passed_count INTEGER,
                failed_count INTEGER,
                skipped_count INTEGER,
                review_verdict TEXT,
                changed_files_json TEXT NOT NULL DEFAULT '[]',
                artifact_path TEXT,
                artifact_size_bytes INTEGER NOT NULL DEFAULT 0,
                timestamp_ms INTEGER NOT NULL,
                FOREIGN KEY(task_id) REFERENCES tasks(task_id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_verif_evidence_task ON verification_evidence(task_id, part_id, timestamp_ms)")

        // 7. Shared persistent chat drafts (Solo + AI Team)
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS chat_drafts (
                draft_key TEXT PRIMARY KEY,
                project_id TEXT NOT NULL,
                conversation_id TEXT NOT NULL,
                mode TEXT NOT NULL,
                draft_text TEXT NOT NULL DEFAULT '',
                cursor_start INTEGER NOT NULL DEFAULT 0,
                cursor_end INTEGER NOT NULL DEFAULT 0,
                attachments_json TEXT NOT NULL DEFAULT '[]',
                revision INTEGER NOT NULL DEFAULT 0,
                updated_at_ms INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_chat_drafts_project ON chat_drafts(project_id, mode)")
    }

    private fun migrateV8ToV9(db: SQLiteDatabase) {
        // Non-destructive v8 -> v9 migration: Developer Intelligence & Persistent Experience Repository
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS developer_preferences (
                preference_id TEXT PRIMARY KEY,
                profile_id TEXT NOT NULL,
                owner_id TEXT NOT NULL,
                schema_version INTEGER NOT NULL DEFAULT 1,
                category TEXT NOT NULL,
                pref_key TEXT NOT NULL,
                pref_value TEXT NOT NULL,
                confidence_score REAL NOT NULL DEFAULT 0.35,
                evidence_count INTEGER NOT NULL DEFAULT 1,
                source_type TEXT NOT NULL,
                first_observed_at_ms INTEGER NOT NULL,
                last_observed_at_ms INTEGER NOT NULL,
                explicitly_confirmed INTEGER NOT NULL DEFAULT 0,
                user_override INTEGER NOT NULL DEFAULT 0,
                active INTEGER NOT NULL DEFAULT 1,
                review_after_ms INTEGER,
                expires_at_ms INTEGER,
                conflicting_values_json TEXT NOT NULL DEFAULT '[]',
                notes TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_dev_prefs_owner_active ON developer_preferences(owner_id, active, category)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_dev_prefs_owner_key ON developer_preferences(owner_id, category, pref_key)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS experience_memories (
                experience_id TEXT PRIMARY KEY,
                owner_id TEXT NOT NULL,
                source_project_id TEXT NOT NULL,
                source_task_id TEXT,
                source_execution_id TEXT,
                category TEXT NOT NULL,
                title TEXT NOT NULL,
                problem_description TEXT NOT NULL,
                error_symptoms TEXT NOT NULL DEFAULT '',
                root_cause TEXT NOT NULL DEFAULT '',
                bug_fingerprint_json TEXT NOT NULL DEFAULT '{}',
                tech_stack_json TEXT NOT NULL DEFAULT '[]',
                framework_versions_json TEXT NOT NULL DEFAULT '{}',
                relevant_symbols_json TEXT NOT NULL DEFAULT '[]',
                diagnostic_procedure TEXT NOT NULL DEFAULT '',
                solution TEXT NOT NULL DEFAULT '',
                alternative_solutions_json TEXT NOT NULL DEFAULT '[]',
                failed_attempt_details TEXT NOT NULL DEFAULT '',
                verification_method TEXT NOT NULL DEFAULT '',
                verification_evidence_json TEXT NOT NULL DEFAULT '[]',
                confidence_score REAL NOT NULL DEFAULT 0.40,
                reusability_score REAL NOT NULL DEFAULT 0.40,
                tags_json TEXT NOT NULL DEFAULT '[]',
                content_sha256 TEXT NOT NULL DEFAULT '',
                created_at_ms INTEGER NOT NULL,
                last_verified_at_ms INTEGER,
                last_reused_at_ms INTEGER,
                reuse_count INTEGER NOT NULL DEFAULT 0,
                successful_reuse_count INTEGER NOT NULL DEFAULT 0,
                failed_reuse_count INTEGER NOT NULL DEFAULT 0,
                incompatible_envs_json TEXT NOT NULL DEFAULT '[]',
                status TEXT NOT NULL DEFAULT 'CANDIDATE',
                superseded_by_experience_id TEXT,
                is_deleted INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_exp_owner_status ON experience_memories(owner_id, is_deleted, status, category)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_exp_source_project ON experience_memories(owner_id, source_project_id, is_deleted)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_exp_sha256 ON experience_memories(content_sha256)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS experience_revisions (
                revision_id TEXT PRIMARY KEY,
                experience_id TEXT NOT NULL,
                previous_experience_id TEXT,
                revision_number INTEGER NOT NULL DEFAULT 1,
                reason TEXT NOT NULL,
                previous_solution_summary TEXT NOT NULL DEFAULT '',
                new_solution_summary TEXT NOT NULL DEFAULT '',
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_exp_rev_exp ON experience_revisions(experience_id, created_at_ms)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS knowledge_reviews (
                review_id TEXT PRIMARY KEY,
                experience_id TEXT NOT NULL,
                owner_id TEXT NOT NULL,
                source_project_id TEXT NOT NULL,
                target_project_id TEXT NOT NULL,
                target_task_id TEXT,
                decision TEXT NOT NULL,
                compatibility_score REAL NOT NULL DEFAULT 0.0,
                rationale TEXT NOT NULL,
                environment_differences_json TEXT NOT NULL DEFAULT '[]',
                reviewer_id TEXT NOT NULL,
                reviewed_at_ms INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_krev_exp ON knowledge_reviews(experience_id, reviewed_at_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_krev_target_proj ON knowledge_reviews(target_project_id, reviewed_at_ms DESC)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS experience_reuse_events (
                reuse_event_id TEXT PRIMARY KEY,
                experience_id TEXT NOT NULL,
                owner_id TEXT NOT NULL,
                source_project_id TEXT NOT NULL,
                target_project_id TEXT NOT NULL,
                target_task_id TEXT,
                requesting_agent_id TEXT NOT NULL,
                succeeded INTEGER NOT NULL DEFAULT 1,
                environment_summary TEXT NOT NULL DEFAULT '',
                outcome_notes TEXT NOT NULL DEFAULT '',
                timestamp_ms INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_reuse_exp ON experience_reuse_events(experience_id, timestamp_ms DESC)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS learning_events (
                event_id TEXT PRIMARY KEY,
                owner_id TEXT NOT NULL,
                project_id TEXT,
                task_id TEXT,
                experience_id TEXT,
                event_type TEXT NOT NULL,
                summary TEXT NOT NULL,
                details TEXT NOT NULL DEFAULT '',
                timestamp_ms INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_learning_events_owner_ts ON learning_events(owner_id, timestamp_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_learning_events_proj_ts ON learning_events(project_id, timestamp_ms DESC)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS project_knowledge_policies (
                owner_id TEXT NOT NULL,
                project_id TEXT NOT NULL,
                learning_enabled INTEGER NOT NULL DEFAULT 1,
                learning_mode TEXT NOT NULL DEFAULT 'HYBRID',
                cross_project_approval_mode TEXT NOT NULL DEFAULT 'REVIEW',
                allow_cross_project_export INTEGER NOT NULL DEFAULT 1,
                allow_cross_project_import INTEGER NOT NULL DEFAULT 1,
                max_experiences_retained INTEGER NOT NULL DEFAULT 500,
                retention_days INTEGER NOT NULL DEFAULT 365,
                updated_at_ms INTEGER NOT NULL,
                PRIMARY KEY (owner_id, project_id)
            )
            """.trimIndent(),
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS adaptive_config_history (
                history_id TEXT PRIMARY KEY,
                owner_id TEXT NOT NULL,
                project_id TEXT NOT NULL,
                preset TEXT NOT NULL,
                mode TEXT NOT NULL,
                config_snapshot_json TEXT NOT NULL DEFAULT '{}',
                reason TEXT NOT NULL,
                applied INTEGER NOT NULL DEFAULT 0,
                rolled_back INTEGER NOT NULL DEFAULT 0,
                timestamp_ms INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_adaptive_cfg_owner ON adaptive_config_history(owner_id, project_id, timestamp_ms DESC)")
    }

    companion object {
        const val DATABASE_NAME = "orqen_autonomous_tasks.db"
        const val DATABASE_VERSION = 10
        private val instances = java.util.concurrent.ConcurrentHashMap<String, OrqenTaskDatabaseHelper>()

        /**
         * Process-wide singleton per database name so UI, AI Team workers, CollaborationStore,
         * McpStore, and background JobScheduler recovery all share one serialized SQLite connection
         * pool instead of competing across multiple file connections (prevents SQLITE_BUSY).
         */
        fun getInstance(context: Context, dbName: String = DATABASE_NAME): OrqenTaskDatabaseHelper {
            val appCtx = context.applicationContext
            return instances[dbName] ?: synchronized(instances) {
                instances.getOrPut(dbName) { OrqenTaskDatabaseHelper(appCtx, dbName) }
            }
        }
    }
}

class SqliteOrqenTaskStore(
    private val dbHelper: OrqenTaskDatabaseHelper,
) : OrqenTaskStore {

    constructor(context: Context) : this(OrqenTaskDatabaseHelper.getInstance(context))

    override val schemaVersion: Int
        get() = OrqenTaskDatabaseHelper.DATABASE_VERSION

    override fun <T> runInTransaction(block: () -> T): T {
        val retryDelaysMs = longArrayOf(50L, 150L, 350L, 700L)
        var attempt = 0
        while (true) {
            try {
                val db = dbHelper.writableDatabase
                db.beginTransactionNonExclusive()
                return try {
                    val result = block()
                    db.setTransactionSuccessful()
                    result
                } finally {
                    db.endTransaction()
                }
            } catch (err: android.database.sqlite.SQLiteDatabaseLockedException) {
                if (attempt >= retryDelaysMs.size) throw err
                Thread.sleep(retryDelaysMs[attempt])
                attempt++
            }
        }
    }

    override fun validateIntegrity(): Boolean {
        val db = dbHelper.readableDatabase
        return db.rawQuery("PRAGMA integrity_check", null).use { c ->
            c.moveToFirst() && c.getString(0).equals("ok", ignoreCase = true)
        }
    }

    /**
     * P0 Fix: Performs an UPDATE-then-INSERT upsert instead of `CONFLICT_REPLACE`
     * (`INSERT OR REPLACE`). With `PRAGMA foreign_keys = ON`, SQLite's `INSERT OR REPLACE`
     * deletes the existing row before inserting, which fires `ON DELETE CASCADE` and wipes
     * child rows (`task_steps`, `agent_reviews`, `verification_evidence`, `checkpoints`, etc.).
     */
    private fun upsertSafe(
        table: String,
        cv: ContentValues,
        whereClause: String,
        whereArgs: Array<String>,
    ) {
        val db = dbHelper.writableDatabase
        val updated = db.update(table, cv, whereClause, whereArgs)
        if (updated == 0) {
            db.insertOrThrow(table, null, cv)
        }
    }

    override fun upsertProject(project: ProjectEntity) {
        val cv = ContentValues().apply {
            put("project_id", project.projectId)
            put("project_name", project.projectName)
            put("workspace_path", project.workspacePath)
            put("created_at", project.createdAt)
            put("updated_at", project.updatedAt)
            put("project_memory", project.projectMemory)
            put("active_task_ids", encodeStringList(project.activeTaskIds))
            put("workspace_kind", project.workspaceKind)
            put("project_type", project.projectType)
            put("icon_id", project.iconId)
            put("custom_icon_ref", project.customIconRef)
        }
        upsertSafe("projects", cv, "project_id = ?", arrayOf(project.projectId))
    }

    override fun getProject(projectId: String): ProjectEntity? {
        return dbHelper.readableDatabase.query(
            "projects", null, "project_id = ?", arrayOf(projectId), null, null, null,
        ).use { c -> if (c.moveToFirst()) c.toProjectEntity() else null }
    }

    override fun listProjects(): List<ProjectEntity> {
        val list = mutableListOf<ProjectEntity>()
        dbHelper.readableDatabase.query(
            "projects", null, null, null, null, null, "updated_at DESC",
        ).use { c -> while (c.moveToNext()) list.add(c.toProjectEntity()) }
        return list
    }

    override fun upsertConversation(conversation: ConversationEntity) {
        val cv = ContentValues().apply {
            put("conversation_id", conversation.conversationId)
            put("project_id", conversation.projectId)
            put("title", conversation.title)
            put("created_at", conversation.createdAt)
            put("updated_at", conversation.updatedAt)
            put("context_summary", conversation.contextSummary)
            put("linked_task_ids", encodeStringList(conversation.linkedTaskIds))
            put("active_agent_id", conversation.activeAgentId)
            put("archived", if (conversation.archived) 1 else 0)
        }
        upsertSafe("conversations", cv, "conversation_id = ?", arrayOf(conversation.conversationId))
    }

    override fun getConversation(conversationId: String): ConversationEntity? {
        return dbHelper.readableDatabase.query(
            "conversations", null, "conversation_id = ?", arrayOf(conversationId), null, null, null,
        ).use { c -> if (c.moveToFirst()) c.toConversationEntity() else null }
    }

    override fun listConversationsForProject(projectId: String, includeArchived: Boolean): List<ConversationEntity> {
        val sel = if (includeArchived) "project_id = ?" else "project_id = ? AND archived = 0"
        val list = mutableListOf<ConversationEntity>()
        dbHelper.readableDatabase.query(
            "conversations", null, sel, arrayOf(projectId), null, null, "updated_at DESC",
        ).use { c -> while (c.moveToNext()) list.add(c.toConversationEntity()) }
        return list
    }

    override fun deleteConversationOnly(conversationId: String) {
        dbHelper.writableDatabase.delete("conversations", "conversation_id = ?", arrayOf(conversationId))
    }

    override fun linkTaskToConversation(ref: TaskConversationCrossRef) {
        val cv = ContentValues().apply {
            put("task_id", ref.taskId)
            put("conversation_id", ref.conversationId)
            put("linked_at", ref.linkedAt)
            put("linked_by", ref.linkedBy)
            put("relationship_type", ref.relationshipType)
        }
        dbHelper.writableDatabase.insertWithOnConflict(
            "task_conversation_cross_ref", null, cv, SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    override fun unlinkTaskFromConversation(conversationId: String, taskId: String) {
        dbHelper.writableDatabase.delete(
            "task_conversation_cross_ref",
            "conversation_id = ? AND task_id = ?",
            arrayOf(conversationId, taskId),
        )
    }

    override fun listTasksForConversation(conversationId: String): List<TaskEntity> {
        val list = mutableListOf<TaskEntity>()
        dbHelper.readableDatabase.rawQuery(
            """
            SELECT t.* FROM tasks t
            INNER JOIN task_conversation_cross_ref r ON t.task_id = r.task_id
            WHERE r.conversation_id = ?
            ORDER BY t.updated_at DESC
            """.trimIndent(),
            arrayOf(conversationId),
        ).use { c -> while (c.moveToNext()) list.add(c.toTaskEntity()) }
        return list
    }

    override fun listConversationsForTask(taskId: String): List<ConversationEntity> {
        val list = mutableListOf<ConversationEntity>()
        dbHelper.readableDatabase.rawQuery(
            """
            SELECT c.* FROM conversations c
            INNER JOIN task_conversation_cross_ref r ON c.conversation_id = r.conversation_id
            WHERE r.task_id = ?
            ORDER BY c.updated_at DESC
            """.trimIndent(),
            arrayOf(taskId),
        ).use { c -> while (c.moveToNext()) list.add(c.toConversationEntity()) }
        return list
    }

    override fun insertConversationMessage(message: ConversationMessageEntity) {
        val cv = ContentValues().apply {
            put("message_id", message.messageId)
            put("conversation_id", message.conversationId)
            put("project_id", message.projectId)
            put("sender_id", message.senderId)
            put("sender_name", message.senderName)
            put("is_user", if (message.isUser) 1 else 0)
            put("content", message.content)
            put("related_task_id", message.relatedTaskId)
            put("timestamp", message.timestamp)
        }
        dbHelper.writableDatabase.insertWithOnConflict("conversation_messages", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun listConversationMessages(conversationId: String, limit: Int): List<ConversationMessageEntity> {
        val list = mutableListOf<ConversationMessageEntity>()
        dbHelper.readableDatabase.query(
            "conversation_messages", null, "conversation_id = ?", arrayOf(conversationId),
            null, null, "timestamp ASC", limit.toString(),
        ).use { c -> while (c.moveToNext()) list.add(c.toConversationMessageEntity()) }
        return list
    }

    override fun listConversationMessagesPaged(conversationId: String, offset: Int, limit: Int): List<ConversationMessageEntity> {
        val list = mutableListOf<ConversationMessageEntity>()
        dbHelper.readableDatabase.rawQuery(
            "SELECT * FROM conversation_messages WHERE conversation_id = ? ORDER BY timestamp ASC LIMIT ? OFFSET ?",
            arrayOf(conversationId, limit.coerceAtLeast(0).toString(), offset.coerceAtLeast(0).toString()),
        ).use { c -> while (c.moveToNext()) list.add(c.toConversationMessageEntity()) }
        return list
    }

    override fun upsertTask(task: TaskEntity) {
        val cv = ContentValues().apply {
            put("task_id", task.taskId)
            put("project_id", task.projectId)
            put("title", task.title)
            put("description", task.description)
            put("status", task.status.name)
            put("priority", task.priority)
            put("created_at", task.createdAt)
            put("updated_at", task.updatedAt)
            if (task.startedAt != null) put("started_at", task.startedAt) else putNull("started_at")
            if (task.completedAt != null) put("completed_at", task.completedAt) else putNull("completed_at")
            put("owner_stop_requested", if (task.ownerStopRequested) 1 else 0)
            put("pause_requested", if (task.pauseRequested) 1 else 0)
            put("current_step_id", task.currentStepId)
            put("execution_mode", task.executionMode.name)
            put("retry_count", task.retryCount)
            put("last_error", task.lastError)
            put("budget_json", encodeBudget(task.budgetConfiguration))
            put("criteria_json", encodeCriteria(task.completionCriteria))
            put("total_input_tokens", task.totalInputTokens)
            put("total_output_tokens", task.totalOutputTokens)
            put("actual_cost_usd", task.actualCostUsd)
            put("task_memory", task.taskMemory)
            put("execution_lease_owner", task.executionLeaseOwner)
            put("last_heartbeat_at", task.lastHeartbeatAt)
            put("plan_id", task.planId)
            put("plan_version", task.planVersion)
            put("current_part_id", task.currentPartId)
        }
        upsertSafe("tasks", cv, "task_id = ?", arrayOf(task.taskId))
    }

    override fun getTask(taskId: String): TaskEntity? {
        return dbHelper.readableDatabase.query(
            "tasks", null, "task_id = ?", arrayOf(taskId), null, null, null,
        ).use { c -> if (c.moveToFirst()) c.toTaskEntity() else null }
    }

    override fun listTasksForProject(projectId: String): List<TaskEntity> {
        val list = mutableListOf<TaskEntity>()
        dbHelper.readableDatabase.query(
            "tasks", null, "project_id = ?", arrayOf(projectId), null, null, "updated_at DESC",
        ).use { c -> while (c.moveToNext()) list.add(c.toTaskEntity()) }
        return list
    }

    override fun listAllTasks(): List<TaskEntity> {
        val list = mutableListOf<TaskEntity>()
        dbHelper.readableDatabase.query(
            "tasks", null, null, null, null, null, "updated_at DESC",
        ).use { c -> while (c.moveToNext()) list.add(c.toTaskEntity()) }
        return list
    }

    override fun findStaleRunningTasks(staleThresholdMs: Long, nowMs: Long): List<TaskEntity> {
        val cutoff = nowMs - staleThresholdMs
        val list = mutableListOf<TaskEntity>()
        dbHelper.readableDatabase.query(
            "tasks",
            null,
            "status = ? AND owner_stop_requested = 0 AND last_heartbeat_at <= ?",
            arrayOf(PersistentTaskStatus.RUNNING.name, cutoff.toString()),
            null, null, "updated_at DESC",
        ).use { c -> while (c.moveToNext()) list.add(c.toTaskEntity()) }
        return list
    }

    override fun findRecoverableTasks(): List<TaskEntity> {
        val list = mutableListOf<TaskEntity>()
        dbHelper.readableDatabase.query(
            "tasks",
            null,
            "owner_stop_requested = 0 AND pause_requested = 0 AND status IN (?, ?)",
            arrayOf(PersistentTaskStatus.RUNNING.name, PersistentTaskStatus.QUEUED.name),
            null, null, "priority DESC, updated_at ASC",
        ).use { c -> while (c.moveToNext()) list.add(c.toTaskEntity()) }
        return list
    }

    override fun upsertStep(step: TaskStepEntity) {
        val cv = ContentValues().apply {
            put("step_id", step.stepId)
            put("task_id", step.taskId)
            put("sequence_number", step.sequenceNumber)
            put("title", step.title)
            put("description", step.description)
            put("assigned_agent_id", step.assignedAgentId)
            put("status", step.status.name)
            put("dependencies_json", encodeStringList(step.dependencies))
            put("input_context", step.inputContext)
            put("output_summary", step.outputSummary)
            put("target_files_json", encodeStringList(step.targetFiles))
            put("requires_review", if (step.requiresReview) 1 else 0)
            put("created_at", step.createdAt)
            if (step.startedAt != null) put("started_at", step.startedAt) else putNull("started_at")
            if (step.completedAt != null) put("completed_at", step.completedAt) else putNull("completed_at")
            put("checkpoint_id", step.checkpointId)
            put("retry_count", step.retryCount)
            put("idempotency_key", step.idempotencyKey)
            put("part_id", step.partId)
            put("test_command", step.testCommand)
        }
        upsertSafe("task_steps", cv, "step_id = ?", arrayOf(step.stepId))
    }

    override fun getStep(stepId: String): TaskStepEntity? {
        return dbHelper.readableDatabase.query(
            "task_steps", null, "step_id = ?", arrayOf(stepId), null, null, null,
        ).use { c -> if (c.moveToFirst()) c.toTaskStepEntity() else null }
    }

    override fun listStepsForTask(taskId: String): List<TaskStepEntity> {
        val list = mutableListOf<TaskStepEntity>()
        dbHelper.readableDatabase.query(
            "task_steps", null, "task_id = ?", arrayOf(taskId), null, null, "sequence_number ASC",
        ).use { c -> while (c.moveToNext()) list.add(c.toTaskStepEntity()) }
        return list
    }

    override fun findStaleRunningSteps(taskId: String): List<TaskStepEntity> {
        val list = mutableListOf<TaskStepEntity>()
        dbHelper.readableDatabase.query(
            "task_steps", null, "task_id = ? AND status = ?",
            arrayOf(taskId, StepStatus.RUNNING.name), null, null, "sequence_number ASC",
        ).use { c -> while (c.moveToNext()) list.add(c.toTaskStepEntity()) }
        return list
    }

    override fun insertExecution(execution: AgentExecutionEntity) {
        updateExecution(execution)
    }

    override fun updateExecution(execution: AgentExecutionEntity) {
        val cv = ContentValues().apply {
            put("execution_id", execution.executionId)
            put("task_id", execution.taskId)
            put("step_id", execution.stepId)
            put("agent_id", execution.agentId)
            put("provider_id", execution.providerId)
            put("model_id", execution.modelId)
            put("request_id", execution.requestId)
            put("execution_status", execution.executionStatus)
            put("started_at", execution.startedAt)
            if (execution.completedAt != null) put("completed_at", execution.completedAt) else putNull("completed_at")
            put("error_type", execution.errorType)
            put("error_message", execution.errorMessage)
            put("input_tokens", execution.inputTokens)
            put("output_tokens", execution.outputTokens)
            put("estimated_cost_usd", execution.estimatedCostUsd)
            if (execution.processPid != null) put("process_pid", execution.processPid) else putNull("process_pid")
        }
        upsertSafe("agent_executions", cv, "execution_id = ?", arrayOf(execution.executionId))
    }

    override fun listExecutionsForTask(taskId: String): List<AgentExecutionEntity> {
        val list = mutableListOf<AgentExecutionEntity>()
        dbHelper.readableDatabase.query(
            "agent_executions", null, "task_id = ?", arrayOf(taskId), null, null, "started_at ASC",
        ).use { c -> while (c.moveToNext()) list.add(c.toAgentExecutionEntity()) }
        return list
    }

    override fun insertCheckpoint(checkpoint: CheckpointEntity) {
        val cv = ContentValues().apply {
            put("checkpoint_id", checkpoint.checkpointId)
            put("task_id", checkpoint.taskId)
            put("step_id", checkpoint.stepId)
            put("checkpoint_type", checkpoint.checkpointType)
            put("workspace_path", checkpoint.workspacePath)
            put("workspace_snapshot_json", encodeStringMap(checkpoint.workspaceSnapshot))
            put("modified_files_json", encodeStringList(checkpoint.modifiedFiles))
            put("git_commit_sha", checkpoint.gitCommitSha)
            put("context_summary", SecretSanitizer.sanitize(checkpoint.contextSummary))
            put("is_valid", if (checkpoint.isValid) 1 else 0)
            put("timestamp", checkpoint.timestamp)
        }
        dbHelper.writableDatabase.insertWithOnConflict("checkpoints", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun getLatestCheckpoint(taskId: String): CheckpointEntity? {
        return dbHelper.readableDatabase.query(
            "checkpoints", null, "task_id = ? AND is_valid = 1", arrayOf(taskId), null, null, "timestamp DESC", "1",
        ).use { c -> if (c.moveToFirst()) c.toCheckpointEntity() else null }
    }

    override fun listCheckpointsForTask(taskId: String): List<CheckpointEntity> {
        val list = mutableListOf<CheckpointEntity>()
        dbHelper.readableDatabase.query(
            "checkpoints", null, "task_id = ?", arrayOf(taskId), null, null, "timestamp DESC",
        ).use { c -> while (c.moveToNext()) list.add(c.toCheckpointEntity()) }
        return list
    }

    override fun markCheckpointInvalid(checkpointId: String) {
        val cv = ContentValues().apply { put("is_valid", 0) }
        dbHelper.writableDatabase.update("checkpoints", cv, "checkpoint_id = ?", arrayOf(checkpointId))
    }

    override fun insertAgentMessage(message: AgentMessageEntity) {
        val cv = ContentValues().apply {
            put("message_id", message.messageId)
            put("task_id", message.taskId)
            put("from_agent_id", message.fromAgentId)
            put("to_agent_id", message.toAgentId)
            put("message_type", message.messageType.name)
            put("content", SecretSanitizer.sanitize(message.content))
            put("related_step_id", message.relatedStepId)
            put("timestamp", message.timestamp)
        }
        dbHelper.writableDatabase.insertWithOnConflict("agent_messages", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun listAgentMessagesForTask(taskId: String, limit: Int): List<AgentMessageEntity> {
        val list = mutableListOf<AgentMessageEntity>()
        dbHelper.readableDatabase.query(
            "agent_messages", null, "task_id = ?", arrayOf(taskId), null, null, "timestamp ASC", limit.toString(),
        ).use { c -> while (c.moveToNext()) list.add(c.toAgentMessageEntity()) }
        return list
    }

    override fun listAgentMessagesPaged(taskId: String, offset: Int, limit: Int): List<AgentMessageEntity> {
        val list = mutableListOf<AgentMessageEntity>()
        dbHelper.readableDatabase.rawQuery(
            "SELECT * FROM agent_messages WHERE task_id = ? ORDER BY timestamp ASC LIMIT ? OFFSET ?",
            arrayOf(taskId, limit.coerceAtLeast(0).toString(), offset.coerceAtLeast(0).toString()),
        ).use { c -> while (c.moveToNext()) list.add(c.toAgentMessageEntity()) }
        return list
    }

    override fun insertTaskEvent(event: TaskEventEntity) {
        val nextSeq = if (event.sequenceNumber > 0L) {
            event.sequenceNumber
        } else {
            dbHelper.readableDatabase.rawQuery(
                "SELECT COALESCE(MAX(sequence_number), 0) + 1 FROM task_events WHERE task_id = ?",
                arrayOf(event.taskId),
            ).use { c -> if (c.moveToFirst()) c.getLong(0) else 1L }
        }
        val cv = ContentValues().apply {
            put("event_id", event.eventId)
            put("task_id", event.taskId)
            put("step_id", event.stepId)
            put("event_type", event.eventType)
            put("event_payload", SecretSanitizer.sanitize(event.eventPayload))
            put("sequence_number", nextSeq)
            put("timestamp", event.timestamp)
        }
        dbHelper.writableDatabase.insertWithOnConflict("task_events", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun listTaskEvents(taskId: String, limit: Int): List<TaskEventEntity> {
        val list = mutableListOf<TaskEventEntity>()
        dbHelper.readableDatabase.query(
            "task_events", null, "task_id = ?", arrayOf(taskId), null, null, "sequence_number ASC, timestamp ASC", limit.toString(),
        ).use { c -> while (c.moveToNext()) list.add(c.toTaskEventEntity()) }
        return list
    }

    override fun listTaskEventsPaged(taskId: String, offset: Int, limit: Int): List<TaskEventEntity> {
        val list = mutableListOf<TaskEventEntity>()
        dbHelper.readableDatabase.rawQuery(
            "SELECT * FROM task_events WHERE task_id = ? ORDER BY sequence_number ASC, timestamp ASC LIMIT ? OFFSET ?",
            arrayOf(taskId, limit.coerceAtLeast(0).toString(), offset.coerceAtLeast(0).toString()),
        ).use { c -> while (c.moveToNext()) list.add(c.toTaskEventEntity()) }
        return list
    }

    override fun isMigrationCompleted(markerKey: String): Boolean {
        return dbHelper.readableDatabase.query(
            "migration_markers", arrayOf("marker_key"), "marker_key = ?", arrayOf(markerKey), null, null, null,
        ).use { c -> c.moveToFirst() }
    }

    override fun markMigrationCompleted(markerKey: String, details: String) {
        val cv = ContentValues().apply {
            put("marker_key", markerKey)
            put("details", details)
            put("completed_at", System.currentTimeMillis())
        }
        dbHelper.writableDatabase.insertWithOnConflict("migration_markers", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun recordIdempotency(record: IdempotencyRecordEntity) {
        val cv = ContentValues().apply {
            put("idempotency_key", record.idempotencyKey)
            put("task_id", record.taskId)
            put("step_id", record.stepId)
            put("operation_type", record.operationType)
            put("result_summary", record.resultSummary)
            put("completed_at", record.completedAt)
        }
        dbHelper.writableDatabase.insertWithOnConflict("idempotency_records", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun findIdempotency(idempotencyKey: String): IdempotencyRecordEntity? {
        return dbHelper.readableDatabase.query(
            "idempotency_records", null, "idempotency_key = ?", arrayOf(idempotencyKey), null, null, null,
        ).use { c ->
            if (!c.moveToFirst()) return@use null
            IdempotencyRecordEntity(
                idempotencyKey = c.getString(c.getColumnIndexOrThrow("idempotency_key")),
                taskId = c.getString(c.getColumnIndexOrThrow("task_id")),
                stepId = c.getString(c.getColumnIndexOrThrow("step_id")),
                operationType = c.getString(c.getColumnIndexOrThrow("operation_type")),
                resultSummary = c.getString(c.getColumnIndexOrThrow("result_summary")),
                completedAt = c.getLong(c.getColumnIndexOrThrow("completed_at")),
            )
        }
    }

    override fun upsertAgentSession(session: AgentSessionEntity) {
        val cv = ContentValues().apply {
            put("session_id", session.sessionId)
            put("agent_id", session.agentId)
            put("project_id", session.projectId)
            put("task_id", session.taskId)
            put("assignment_id", session.assignmentId)
            put("provider_id", session.providerId)
            put("model_id", session.modelId)
            put("native_conversation_id", session.nativeConversationId)
            put("status", session.status)
            put("created_at", session.createdAt)
            put("updated_at", session.updatedAt)
        }
        upsertSafe("agent_sessions", cv, "session_id = ?", arrayOf(session.sessionId))
    }

    override fun getAgentSession(sessionId: String): AgentSessionEntity? {
        return dbHelper.readableDatabase.query(
            "agent_sessions", null, "session_id = ?", arrayOf(sessionId), null, null, null,
        ).use { c -> if (c.moveToFirst()) c.toAgentSessionEntity() else null }
    }

    override fun findActiveAgentSession(agentId: String, projectId: String, taskId: String?): AgentSessionEntity? {
        val (sel, args) = if (taskId != null) {
            "agent_id = ? AND project_id = ? AND task_id = ? AND status = 'ACTIVE'" to arrayOf(agentId, projectId, taskId)
        } else {
            "agent_id = ? AND project_id = ? AND status = 'ACTIVE'" to arrayOf(agentId, projectId)
        }
        return dbHelper.readableDatabase.query(
            "agent_sessions", null, sel, args, null, null, "updated_at DESC", "1",
        ).use { c -> if (c.moveToFirst()) c.toAgentSessionEntity() else null }
    }

    override fun listAgentSessionsForProject(projectId: String): List<AgentSessionEntity> {
        val list = mutableListOf<AgentSessionEntity>()
        dbHelper.readableDatabase.query(
            "agent_sessions", null, "project_id = ?", arrayOf(projectId), null, null, "updated_at DESC",
        ).use { c -> while (c.moveToNext()) list.add(c.toAgentSessionEntity()) }
        return list
    }

    override fun insertVerificationEvidence(evidence: VerificationEvidenceEntity) {
        val cv = ContentValues().apply {
            put("evidence_id", evidence.evidenceId)
            put("task_id", evidence.taskId)
            put("part_id", evidence.partId)
            put("source_revision", evidence.sourceRevision)
            put("run_id", evidence.runId)
            put("github_repository", evidence.githubRepository)
            put("step_id", evidence.stepId)
            put("evidence_type", evidence.evidenceType)
            put("command", evidence.command)
            put("working_dir", evidence.workingDir)
            if (evidence.exitCode != null) put("exit_code", evidence.exitCode) else putNull("exit_code")
            put("stdout", SecretSanitizer.sanitize(evidence.stdout))
            put("stderr", SecretSanitizer.sanitize(evidence.stderr))
            if (evidence.passedCount != null) put("passed_count", evidence.passedCount) else putNull("passed_count")
            if (evidence.failedCount != null) put("failed_count", evidence.failedCount) else putNull("failed_count")
            if (evidence.skippedCount != null) put("skipped_count", evidence.skippedCount) else putNull("skipped_count")
            put("review_verdict", evidence.reviewVerdict)
            put("changed_files_json", encodeStringList(evidence.changedFiles))
            put("artifact_path", evidence.artifactPath)
            put("artifact_size_bytes", evidence.artifactSizeBytes)
            put("timestamp_ms", evidence.timestampMs)
        }
        dbHelper.writableDatabase.insertWithOnConflict("verification_evidence", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun listVerificationEvidenceForTask(taskId: String): List<VerificationEvidenceEntity> {
        val list = mutableListOf<VerificationEvidenceEntity>()
        dbHelper.readableDatabase.query(
            "verification_evidence", null, "task_id = ?", arrayOf(taskId), null, null, "timestamp_ms ASC",
        ).use { c -> while (c.moveToNext()) list.add(c.toVerificationEvidenceEntity()) }
        return list
    }

    override fun listVerificationEvidenceForPart(taskId: String, partId: String): List<VerificationEvidenceEntity> {
        val list = mutableListOf<VerificationEvidenceEntity>()
        dbHelper.readableDatabase.query(
            "verification_evidence", null, "task_id = ? AND part_id = ?", arrayOf(taskId, partId), null, null, "timestamp_ms ASC",
        ).use { c -> while (c.moveToNext()) list.add(c.toVerificationEvidenceEntity()) }
        return list
    }

    override fun upsertChatDraft(draft: PersistentChatDraftEntity) {
        if (draft.draftText.isEmpty() && draft.attachments.isEmpty()) {
            deleteChatDraft(draft.draftKey)
            return
        }
        val existing = getChatDraft(draft.draftKey)
        if (existing != null && draft.revision < existing.revision) return
        val cv = ContentValues().apply {
            put("draft_key", draft.draftKey)
            put("project_id", draft.projectId)
            put("conversation_id", draft.conversationId)
            put("mode", draft.mode)
            put("draft_text", draft.draftText)
            put("cursor_start", draft.cursorStart)
            put("cursor_end", draft.cursorEnd)
            put("attachments_json", encodeStringList(draft.attachments))
            put("revision", draft.revision)
            put("updated_at_ms", draft.updatedAtMs)
        }
        upsertSafe("chat_drafts", cv, "draft_key = ?", arrayOf(draft.draftKey))
    }

    override fun getChatDraft(draftKey: String): PersistentChatDraftEntity? {
        return dbHelper.readableDatabase.query(
            "chat_drafts", null, "draft_key = ?", arrayOf(draftKey), null, null, null,
        ).use { c -> if (c.moveToFirst()) c.toChatDraftEntity() else null }
    }

    override fun deleteChatDraft(draftKey: String) {
        dbHelper.writableDatabase.delete("chat_drafts", "draft_key = ?", arrayOf(draftKey))
    }

    override fun listAllChatDrafts(): List<PersistentChatDraftEntity> {
        val list = mutableListOf<PersistentChatDraftEntity>()
        dbHelper.readableDatabase.query(
            "chat_drafts", null, null, null, null, null, "updated_at_ms DESC",
        ).use { c -> while (c.moveToNext()) list.add(c.toChatDraftEntity()) }
        return list
    }

    // --- Developer Intelligence & Persistent Experience (v9) ---

    override fun upsertDeveloperPreference(preference: DeveloperPreferenceEntity) {
        val cv = ContentValues().apply {
            put("preference_id", preference.preferenceId)
            put("profile_id", preference.profileId)
            put("owner_id", preference.ownerId)
            put("schema_version", preference.schemaVersion)
            put("category", preference.category.name)
            put("pref_key", preference.key)
            put("pref_value", SecretSanitizer.sanitize(preference.value))
            put("confidence_score", preference.confidenceScore)
            put("evidence_count", preference.evidenceCount)
            put("source_type", preference.sourceType.name)
            put("first_observed_at_ms", preference.firstObservedAtMs)
            put("last_observed_at_ms", preference.lastObservedAtMs)
            put("explicitly_confirmed", if (preference.explicitlyConfirmed) 1 else 0)
            put("user_override", if (preference.userOverride) 1 else 0)
            put("active", if (preference.active) 1 else 0)
            if (preference.reviewAfterMs != null) put("review_after_ms", preference.reviewAfterMs) else putNull("review_after_ms")
            if (preference.expiresAtMs != null) put("expires_at_ms", preference.expiresAtMs) else putNull("expires_at_ms")
            put("conflicting_values_json", encodeStringList(preference.conflictingValuesObserved))
            put("notes", SecretSanitizer.sanitize(preference.notes))
        }
        upsertSafe("developer_preferences", cv, "preference_id = ?", arrayOf(preference.preferenceId))
    }

    override fun getDeveloperPreference(preferenceId: String): DeveloperPreferenceEntity? {
        return dbHelper.readableDatabase.query(
            "developer_preferences", null, "preference_id = ?", arrayOf(preferenceId), null, null, null,
        ).use { c -> if (c.moveToFirst()) c.toDeveloperPreferenceEntity() else null }
    }

    override fun listDeveloperPreferences(ownerId: String, includeInactive: Boolean): List<DeveloperPreferenceEntity> {
        val list = mutableListOf<DeveloperPreferenceEntity>()
        val sel = if (includeInactive) "owner_id = ?" else "owner_id = ? AND active = 1"
        dbHelper.readableDatabase.query(
            "developer_preferences", null, sel, arrayOf(ownerId), null, null, "last_observed_at_ms DESC",
        ).use { c -> while (c.moveToNext()) list.add(c.toDeveloperPreferenceEntity()) }
        return list
    }

    override fun deleteDeveloperPreference(preferenceId: String) {
        dbHelper.writableDatabase.delete("developer_preferences", "preference_id = ?", arrayOf(preferenceId))
    }

    override fun deleteAllDeveloperPreferences(ownerId: String) {
        dbHelper.writableDatabase.delete("developer_preferences", "owner_id = ?", arrayOf(ownerId))
    }

    override fun upsertExperienceMemory(experience: ExperienceMemoryEntity) {
        val cv = ContentValues().apply {
            put("experience_id", experience.experienceId)
            put("owner_id", experience.ownerId)
            put("source_project_id", experience.sourceProjectId)
            put("source_task_id", experience.sourceTaskId)
            put("source_execution_id", experience.sourceExecutionId)
            put("category", experience.category.name)
            put("title", SecretSanitizer.sanitize(experience.title))
            put("problem_description", SecretSanitizer.sanitize(experience.problemDescription))
            put("error_symptoms", SecretSanitizer.sanitize(experience.errorSymptoms))
            put("root_cause", SecretSanitizer.sanitize(experience.rootCause))
            put("bug_fingerprint_json", encodeBugFingerprint(experience.bugFingerprint))
            put("tech_stack_json", encodeStringList(experience.techStack))
            put("framework_versions_json", encodeStringMap(experience.frameworkVersions))
            put("relevant_symbols_json", encodeStringList(experience.relevantSymbols))
            put("diagnostic_procedure", SecretSanitizer.sanitize(experience.diagnosticProcedure))
            put("solution", SecretSanitizer.sanitize(experience.solution))
            put("alternative_solutions_json", encodeStringList(experience.alternativeSolutions.map(SecretSanitizer::sanitize)))
            put("failed_attempt_details", SecretSanitizer.sanitize(experience.failedAttemptDetails))
            put("verification_method", experience.verificationMethod)
            put("verification_evidence_json", encodeVerificationEvidenceRefs(experience.verificationEvidenceRefs))
            put("confidence_score", experience.confidenceScore)
            put("reusability_score", experience.reusabilityScore)
            put("tags_json", encodeStringList(experience.tags))
            put("content_sha256", experience.contentSha256)
            put("created_at_ms", experience.createdAtMs)
            if (experience.lastVerifiedAtMs != null) put("last_verified_at_ms", experience.lastVerifiedAtMs) else putNull("last_verified_at_ms")
            if (experience.lastReusedAtMs != null) put("last_reused_at_ms", experience.lastReusedAtMs) else putNull("last_reused_at_ms")
            put("reuse_count", experience.reuseCount)
            put("successful_reuse_count", experience.successfulReuseCount)
            put("failed_reuse_count", experience.failedReuseCount)
            put("incompatible_envs_json", encodeStringList(experience.incompatibleEnvironments))
            put("status", experience.status.name)
            put("superseded_by_experience_id", experience.supersededByExperienceId)
            put("is_deleted", if (experience.isDeleted) 1 else 0)
        }
        upsertSafe("experience_memories", cv, "experience_id = ?", arrayOf(experience.experienceId))
    }

    override fun getExperienceMemory(experienceId: String): ExperienceMemoryEntity? {
        return dbHelper.readableDatabase.query(
            "experience_memories", null, "experience_id = ?", arrayOf(experienceId), null, null, null,
        ).use { c -> if (c.moveToFirst()) c.toExperienceMemoryEntity() else null }
    }

    override fun listExperienceMemories(
        ownerId: String,
        includeDeleted: Boolean,
        limit: Int,
        offset: Int,
    ): List<ExperienceMemoryEntity> {
        val list = mutableListOf<ExperienceMemoryEntity>()
        val sel = if (includeDeleted) "owner_id = ?" else "owner_id = ? AND is_deleted = 0"
        val lim = "${offset.coerceAtLeast(0)},${limit.coerceAtLeast(0)}"
        dbHelper.readableDatabase.query(
            "experience_memories", null, sel, arrayOf(ownerId), null, null, "created_at_ms DESC", lim,
        ).use { c -> while (c.moveToNext()) list.add(c.toExperienceMemoryEntity()) }
        return list
    }

    override fun listExperienceMemoriesForProject(
        ownerId: String,
        projectId: String,
        includeDeleted: Boolean,
    ): List<ExperienceMemoryEntity> {
        val list = mutableListOf<ExperienceMemoryEntity>()
        val sel = if (includeDeleted) {
            "owner_id = ? AND source_project_id = ?"
        } else {
            "owner_id = ? AND source_project_id = ? AND is_deleted = 0"
        }
        dbHelper.readableDatabase.query(
            "experience_memories", null, sel, arrayOf(ownerId, projectId), null, null, "created_at_ms DESC",
        ).use { c -> while (c.moveToNext()) list.add(c.toExperienceMemoryEntity()) }
        return list
    }

    override fun deleteExperienceMemory(experienceId: String) {
        runInTransaction {
            val db = dbHelper.writableDatabase
            db.delete("experience_revisions", "experience_id = ?", arrayOf(experienceId))
            db.delete("knowledge_reviews", "experience_id = ?", arrayOf(experienceId))
            db.delete("experience_reuse_events", "experience_id = ?", arrayOf(experienceId))
            db.delete("experience_memories", "experience_id = ?", arrayOf(experienceId))
        }
    }

    override fun deleteExperiencesForProject(ownerId: String, projectId: String) {
        runInTransaction {
            val existing = listExperienceMemoriesForProject(ownerId, projectId, includeDeleted = true)
            existing.forEach { deleteExperienceMemory(it.experienceId) }
        }
    }

    override fun deleteAllExperiencesForOwner(ownerId: String) {
        runInTransaction {
            val db = dbHelper.writableDatabase
            val existing = listExperienceMemories(ownerId, includeDeleted = true, limit = 10_000, offset = 0)
            existing.forEach { deleteExperienceMemory(it.experienceId) }
            db.delete("learning_events", "owner_id = ?", arrayOf(ownerId))
        }
    }

    override fun insertExperienceRevision(revision: ExperienceRevisionEntity) {
        val cv = ContentValues().apply {
            put("revision_id", revision.revisionId)
            put("experience_id", revision.experienceId)
            put("previous_experience_id", revision.previousExperienceId)
            put("revision_number", revision.revisionNumber)
            put("reason", SecretSanitizer.sanitize(revision.reason))
            put("previous_solution_summary", SecretSanitizer.sanitize(revision.previousSolutionSummary))
            put("new_solution_summary", SecretSanitizer.sanitize(revision.newSolutionSummary))
            put("created_at_ms", revision.createdAtMs)
        }
        upsertSafe("experience_revisions", cv, "revision_id = ?", arrayOf(revision.revisionId))
    }

    override fun listExperienceRevisions(experienceId: String): List<ExperienceRevisionEntity> {
        val list = mutableListOf<ExperienceRevisionEntity>()
        dbHelper.readableDatabase.query(
            "experience_revisions",
            null,
            "experience_id = ? OR previous_experience_id = ?",
            arrayOf(experienceId, experienceId),
            null,
            null,
            "created_at_ms ASC",
        ).use { c -> while (c.moveToNext()) list.add(c.toExperienceRevisionEntity()) }
        return list
    }

    override fun insertKnowledgeReview(review: KnowledgeReviewEntity) {
        val cv = ContentValues().apply {
            put("review_id", review.reviewId)
            put("experience_id", review.experienceId)
            put("owner_id", review.ownerId)
            put("source_project_id", review.sourceProjectId)
            put("target_project_id", review.targetProjectId)
            put("target_task_id", review.targetTaskId)
            put("decision", review.decision.name)
            put("compatibility_score", review.compatibilityScore)
            put("rationale", SecretSanitizer.sanitize(review.rationale))
            put("environment_differences_json", encodeStringList(review.environmentDifferences))
            put("reviewer_id", review.reviewerId)
            put("reviewed_at_ms", review.reviewedAtMs)
        }
        upsertSafe("knowledge_reviews", cv, "review_id = ?", arrayOf(review.reviewId))
    }

    override fun listKnowledgeReviewsForExperience(experienceId: String): List<KnowledgeReviewEntity> {
        val list = mutableListOf<KnowledgeReviewEntity>()
        dbHelper.readableDatabase.query(
            "knowledge_reviews", null, "experience_id = ?", arrayOf(experienceId), null, null, "reviewed_at_ms DESC",
        ).use { c -> while (c.moveToNext()) list.add(c.toKnowledgeReviewEntity()) }
        return list
    }

    override fun listKnowledgeReviewsForProject(targetProjectId: String, limit: Int): List<KnowledgeReviewEntity> {
        val list = mutableListOf<KnowledgeReviewEntity>()
        dbHelper.readableDatabase.query(
            "knowledge_reviews", null, "target_project_id = ?", arrayOf(targetProjectId), null, null, "reviewed_at_ms DESC", limit.coerceAtLeast(0).toString(),
        ).use { c -> while (c.moveToNext()) list.add(c.toKnowledgeReviewEntity()) }
        return list
    }

    override fun insertExperienceReuseEvent(event: ExperienceReuseEventEntity) {
        val cv = ContentValues().apply {
            put("reuse_event_id", event.reuseEventId)
            put("experience_id", event.experienceId)
            put("owner_id", event.ownerId)
            put("source_project_id", event.sourceProjectId)
            put("target_project_id", event.targetProjectId)
            put("target_task_id", event.targetTaskId)
            put("requesting_agent_id", event.requestingAgentId)
            put("succeeded", if (event.succeeded) 1 else 0)
            put("environment_summary", SecretSanitizer.sanitize(event.environmentSummary))
            put("outcome_notes", SecretSanitizer.sanitize(event.outcomeNotes))
            put("timestamp_ms", event.timestampMs)
        }
        upsertSafe("experience_reuse_events", cv, "reuse_event_id = ?", arrayOf(event.reuseEventId))
    }

    override fun listExperienceReuseEvents(experienceId: String, limit: Int): List<ExperienceReuseEventEntity> {
        val list = mutableListOf<ExperienceReuseEventEntity>()
        dbHelper.readableDatabase.query(
            "experience_reuse_events", null, "experience_id = ?", arrayOf(experienceId), null, null, "timestamp_ms DESC", limit.coerceAtLeast(0).toString(),
        ).use { c -> while (c.moveToNext()) list.add(c.toExperienceReuseEventEntity()) }
        return list
    }

    override fun insertLearningEvent(event: LearningEventEntity) {
        val cv = ContentValues().apply {
            put("event_id", event.eventId)
            put("owner_id", event.ownerId)
            put("project_id", event.projectId)
            put("task_id", event.taskId)
            put("experience_id", event.experienceId)
            put("event_type", event.eventType.name)
            put("summary", SecretSanitizer.sanitize(event.summary))
            put("details", SecretSanitizer.sanitize(event.details))
            put("timestamp_ms", event.timestampMs)
        }
        upsertSafe("learning_events", cv, "event_id = ?", arrayOf(event.eventId))
    }

    override fun listLearningEvents(ownerId: String, projectId: String?, limit: Int): List<LearningEventEntity> {
        val list = mutableListOf<LearningEventEntity>()
        val sel = if (projectId == null) "owner_id = ?" else "owner_id = ? AND project_id = ?"
        val args = if (projectId == null) arrayOf(ownerId) else arrayOf(ownerId, projectId)
        dbHelper.readableDatabase.query(
            "learning_events", null, sel, args, null, null, "timestamp_ms DESC", limit.coerceAtLeast(0).toString(),
        ).use { c -> while (c.moveToNext()) list.add(c.toLearningEventEntity()) }
        return list
    }

    override fun upsertProjectKnowledgePolicy(policy: ProjectKnowledgePolicyEntity) {
        val cv = ContentValues().apply {
            put("owner_id", policy.ownerId)
            put("project_id", policy.projectId)
            put("learning_enabled", if (policy.learningEnabled) 1 else 0)
            put("learning_mode", policy.learningMode.name)
            put("cross_project_approval_mode", policy.crossProjectApprovalMode.name)
            put("allow_cross_project_export", if (policy.allowCrossProjectExport) 1 else 0)
            put("allow_cross_project_import", if (policy.allowCrossProjectImport) 1 else 0)
            put("max_experiences_retained", policy.maxExperiencesRetained)
            put("retention_days", policy.retentionDays)
            put("updated_at_ms", policy.updatedAtMs)
        }
        upsertSafe("project_knowledge_policies", cv, "owner_id = ? AND project_id = ?", arrayOf(policy.ownerId, policy.projectId))
    }

    override fun getProjectKnowledgePolicy(ownerId: String, projectId: String): ProjectKnowledgePolicyEntity? {
        return dbHelper.readableDatabase.query(
            "project_knowledge_policies", null, "owner_id = ? AND project_id = ?", arrayOf(ownerId, projectId), null, null, null,
        ).use { c -> if (c.moveToFirst()) c.toProjectKnowledgePolicyEntity() else null }
    }

    override fun listProjectKnowledgePolicies(ownerId: String): List<ProjectKnowledgePolicyEntity> {
        val list = mutableListOf<ProjectKnowledgePolicyEntity>()
        dbHelper.readableDatabase.query(
            "project_knowledge_policies", null, "owner_id = ?", arrayOf(ownerId), null, null, "updated_at_ms DESC",
        ).use { c -> while (c.moveToNext()) list.add(c.toProjectKnowledgePolicyEntity()) }
        return list
    }

    override fun insertAdaptiveConfigHistory(entry: AdaptiveConfigurationHistoryEntity) {
        val cv = ContentValues().apply {
            put("history_id", entry.historyId)
            put("owner_id", entry.ownerId)
            put("project_id", entry.projectId)
            put("preset", entry.preset.name)
            put("mode", entry.mode.name)
            put("config_snapshot_json", entry.configSnapshotJson)
            put("reason", SecretSanitizer.sanitize(entry.reason))
            put("applied", if (entry.applied) 1 else 0)
            put("rolled_back", if (entry.rolledBack) 1 else 0)
            put("timestamp_ms", entry.timestampMs)
        }
        upsertSafe("adaptive_config_history", cv, "history_id = ?", arrayOf(entry.historyId))
    }

    override fun listAdaptiveConfigHistory(
        ownerId: String,
        projectId: String?,
        limit: Int,
    ): List<AdaptiveConfigurationHistoryEntity> {
        val list = mutableListOf<AdaptiveConfigurationHistoryEntity>()
        val sel = if (projectId == null) "owner_id = ?" else "owner_id = ? AND project_id = ?"
        val args = if (projectId == null) arrayOf(ownerId) else arrayOf(ownerId, projectId)
        dbHelper.readableDatabase.query(
            "adaptive_config_history", null, sel, args, null, null, "timestamp_ms DESC", limit.coerceAtLeast(0).toString(),
        ).use { c -> while (c.moveToNext()) list.add(c.toAdaptiveConfigHistoryEntity()) }
        return list
    }

    override fun updateAdaptiveConfigHistory(entry: AdaptiveConfigurationHistoryEntity) {
        insertAdaptiveConfigHistory(entry)
    }

    // --- Cursor & JSON helpers ---

    private fun Cursor.toProjectEntity() = ProjectEntity(
        projectId = getString(getColumnIndexOrThrow("project_id")),
        projectName = getString(getColumnIndexOrThrow("project_name")),
        workspacePath = getString(getColumnIndexOrThrow("workspace_path")),
        createdAt = getLong(getColumnIndexOrThrow("created_at")),
        updatedAt = getLong(getColumnIndexOrThrow("updated_at")),
        projectMemory = getString(getColumnIndexOrThrow("project_memory")),
        activeTaskIds = decodeStringList(getString(getColumnIndexOrThrow("active_task_ids"))),
        workspaceKind = getStringOrNull("workspace_kind") ?: "APP_PROJECT",
        projectType = getStringOrNull("project_type") ?: "ANDROID",
        iconId = getStringOrNull("icon_id") ?: "android",
        customIconRef = getStringOrNull("custom_icon_ref"),
    )

    private fun Cursor.toConversationEntity() = ConversationEntity(
        conversationId = getString(getColumnIndexOrThrow("conversation_id")),
        projectId = getString(getColumnIndexOrThrow("project_id")),
        title = getString(getColumnIndexOrThrow("title")),
        createdAt = getLong(getColumnIndexOrThrow("created_at")),
        updatedAt = getLong(getColumnIndexOrThrow("updated_at")),
        contextSummary = getString(getColumnIndexOrThrow("context_summary")),
        linkedTaskIds = decodeStringList(getString(getColumnIndexOrThrow("linked_task_ids"))),
        activeAgentId = getStringOrNull("active_agent_id"),
        archived = getInt(getColumnIndexOrThrow("archived")) == 1,
    )

    private fun Cursor.toConversationMessageEntity() = ConversationMessageEntity(
        messageId = getString(getColumnIndexOrThrow("message_id")),
        conversationId = getString(getColumnIndexOrThrow("conversation_id")),
        projectId = getString(getColumnIndexOrThrow("project_id")),
        senderId = getString(getColumnIndexOrThrow("sender_id")),
        senderName = getString(getColumnIndexOrThrow("sender_name")),
        isUser = getInt(getColumnIndexOrThrow("is_user")) == 1,
        content = getString(getColumnIndexOrThrow("content")),
        relatedTaskId = getStringOrNull("related_task_id"),
        timestamp = getLong(getColumnIndexOrThrow("timestamp")),
    )

    private fun Cursor.toTaskEntity() = TaskEntity(
        taskId = getString(getColumnIndexOrThrow("task_id")),
        projectId = getString(getColumnIndexOrThrow("project_id")),
        title = getString(getColumnIndexOrThrow("title")),
        description = getString(getColumnIndexOrThrow("description")),
        status = runCatching { PersistentTaskStatus.valueOf(getString(getColumnIndexOrThrow("status"))) }
            .getOrDefault(PersistentTaskStatus.QUEUED),
        priority = getInt(getColumnIndexOrThrow("priority")),
        createdAt = getLong(getColumnIndexOrThrow("created_at")),
        updatedAt = getLong(getColumnIndexOrThrow("updated_at")),
        startedAt = getLongOrNull("started_at"),
        completedAt = getLongOrNull("completed_at"),
        ownerStopRequested = getInt(getColumnIndexOrThrow("owner_stop_requested")) == 1,
        pauseRequested = getInt(getColumnIndexOrThrow("pause_requested")) == 1,
        currentStepId = getStringOrNull("current_step_id"),
        executionMode = runCatching { ExecutionMode.valueOf(getString(getColumnIndexOrThrow("execution_mode"))) }
            .getOrDefault(ExecutionMode.LOCAL_ANDROID),
        retryCount = getInt(getColumnIndexOrThrow("retry_count")),
        lastError = getStringOrNull("last_error"),
        budgetConfiguration = decodeBudget(getString(getColumnIndexOrThrow("budget_json"))),
        completionCriteria = decodeCriteria(getString(getColumnIndexOrThrow("criteria_json"))),
        totalInputTokens = getLong(getColumnIndexOrThrow("total_input_tokens")),
        totalOutputTokens = getLong(getColumnIndexOrThrow("total_output_tokens")),
        actualCostUsd = getDouble(getColumnIndexOrThrow("actual_cost_usd")),
        taskMemory = getString(getColumnIndexOrThrow("task_memory")),
        executionLeaseOwner = getStringOrNull("execution_lease_owner"),
        lastHeartbeatAt = getLong(getColumnIndexOrThrow("last_heartbeat_at")),
        planId = getStringOrNull("plan_id"),
        planVersion = getIntOrNull("plan_version") ?: 1,
        currentPartId = getStringOrNull("current_part_id"),
    )

    private fun Cursor.toTaskStepEntity() = TaskStepEntity(
        stepId = getString(getColumnIndexOrThrow("step_id")),
        taskId = getString(getColumnIndexOrThrow("task_id")),
        sequenceNumber = getInt(getColumnIndexOrThrow("sequence_number")),
        title = getString(getColumnIndexOrThrow("title")),
        description = getString(getColumnIndexOrThrow("description")),
        assignedAgentId = getString(getColumnIndexOrThrow("assigned_agent_id")),
        status = runCatching { StepStatus.valueOf(getString(getColumnIndexOrThrow("status"))) }
            .getOrDefault(StepStatus.PENDING),
        dependencies = decodeStringList(getString(getColumnIndexOrThrow("dependencies_json"))),
        inputContext = getString(getColumnIndexOrThrow("input_context")),
        outputSummary = getString(getColumnIndexOrThrow("output_summary")),
        targetFiles = decodeStringList(getString(getColumnIndexOrThrow("target_files_json"))),
        requiresReview = getInt(getColumnIndexOrThrow("requires_review")) == 1,
        createdAt = getLong(getColumnIndexOrThrow("created_at")),
        startedAt = getLongOrNull("started_at"),
        completedAt = getLongOrNull("completed_at"),
        checkpointId = getStringOrNull("checkpoint_id"),
        retryCount = getInt(getColumnIndexOrThrow("retry_count")),
        idempotencyKey = getString(getColumnIndexOrThrow("idempotency_key")),
        partId = getStringOrNull("part_id"),
        testCommand = getStringOrNull("test_command").orEmpty(),
    )

    private fun Cursor.toAgentExecutionEntity() = AgentExecutionEntity(
        executionId = getString(getColumnIndexOrThrow("execution_id")),
        taskId = getString(getColumnIndexOrThrow("task_id")),
        stepId = getString(getColumnIndexOrThrow("step_id")),
        agentId = getString(getColumnIndexOrThrow("agent_id")),
        providerId = getString(getColumnIndexOrThrow("provider_id")),
        modelId = getString(getColumnIndexOrThrow("model_id")),
        requestId = getString(getColumnIndexOrThrow("request_id")),
        executionStatus = getString(getColumnIndexOrThrow("execution_status")),
        startedAt = getLong(getColumnIndexOrThrow("started_at")),
        completedAt = getLongOrNull("completed_at"),
        errorType = getStringOrNull("error_type"),
        errorMessage = getStringOrNull("error_message"),
        inputTokens = getLong(getColumnIndexOrThrow("input_tokens")),
        outputTokens = getLong(getColumnIndexOrThrow("output_tokens")),
        estimatedCostUsd = getDouble(getColumnIndexOrThrow("estimated_cost_usd")),
        processPid = getLongOrNull("process_pid"),
    )

    private fun Cursor.toCheckpointEntity() = CheckpointEntity(
        checkpointId = getString(getColumnIndexOrThrow("checkpoint_id")),
        taskId = getString(getColumnIndexOrThrow("task_id")),
        stepId = getString(getColumnIndexOrThrow("step_id")),
        checkpointType = getStringOrNull("checkpoint_type") ?: "STEP_SNAPSHOT",
        workspacePath = getStringOrNull("workspace_path"),
        workspaceSnapshot = decodeStringMap(getString(getColumnIndexOrThrow("workspace_snapshot_json"))),
        modifiedFiles = decodeStringList(getString(getColumnIndexOrThrow("modified_files_json"))),
        gitCommitSha = getStringOrNull("git_commit_sha"),
        contextSummary = getString(getColumnIndexOrThrow("context_summary")),
        isValid = getColumnIndex("is_valid").let { idx -> if (idx >= 0) getInt(idx) == 1 else true },
        timestamp = getLong(getColumnIndexOrThrow("timestamp")),
    )

    private fun Cursor.toAgentMessageEntity() = AgentMessageEntity(
        messageId = getString(getColumnIndexOrThrow("message_id")),
        taskId = getString(getColumnIndexOrThrow("task_id")),
        fromAgentId = getString(getColumnIndexOrThrow("from_agent_id")),
        toAgentId = getString(getColumnIndexOrThrow("to_agent_id")),
        messageType = runCatching { AgentMessageKind.valueOf(getString(getColumnIndexOrThrow("message_type"))) }
            .getOrDefault(AgentMessageKind.AGENT_TO_AGENT),
        content = getString(getColumnIndexOrThrow("content")),
        relatedStepId = getStringOrNull("related_step_id"),
        timestamp = getLong(getColumnIndexOrThrow("timestamp")),
    )

    private fun Cursor.toTaskEventEntity() = TaskEventEntity(
        eventId = getString(getColumnIndexOrThrow("event_id")),
        taskId = getString(getColumnIndexOrThrow("task_id")),
        stepId = getStringOrNull("step_id"),
        eventType = getString(getColumnIndexOrThrow("event_type")),
        eventPayload = getString(getColumnIndexOrThrow("event_payload")),
        sequenceNumber = getLongOrNull("sequence_number") ?: 0L,
        timestamp = getLong(getColumnIndexOrThrow("timestamp")),
    )

    private fun Cursor.toAgentSessionEntity() = AgentSessionEntity(
        sessionId = getString(getColumnIndexOrThrow("session_id")),
        agentId = getString(getColumnIndexOrThrow("agent_id")),
        projectId = getString(getColumnIndexOrThrow("project_id")),
        taskId = getStringOrNull("task_id"),
        assignmentId = getStringOrNull("assignment_id"),
        providerId = getStringOrNull("provider_id") ?: "",
        modelId = getStringOrNull("model_id") ?: "",
        nativeConversationId = getStringOrNull("native_conversation_id"),
        status = getStringOrNull("status") ?: "ACTIVE",
        createdAt = getLong(getColumnIndexOrThrow("created_at")),
        updatedAt = getLong(getColumnIndexOrThrow("updated_at")),
    )

    private fun Cursor.toVerificationEvidenceEntity() = VerificationEvidenceEntity(
        evidenceId = getString(getColumnIndexOrThrow("evidence_id")),
        taskId = getString(getColumnIndexOrThrow("task_id")),
        partId = getStringOrNull("part_id"),
        stepId = getString(getColumnIndexOrThrow("step_id")),
        evidenceType = getString(getColumnIndexOrThrow("evidence_type")),
        command = getStringOrNull("command") ?: "",
        workingDir = getStringOrNull("working_dir") ?: "",
        exitCode = getIntOrNull("exit_code"),
        stdout = getStringOrNull("stdout") ?: "",
        stderr = getStringOrNull("stderr") ?: "",
        passedCount = getIntOrNull("passed_count"),
        failedCount = getIntOrNull("failed_count"),
        skippedCount = getIntOrNull("skipped_count"),
        reviewVerdict = getStringOrNull("review_verdict"),
        changedFiles = decodeStringList(getStringOrNull("changed_files_json")),
        artifactPath = getStringOrNull("artifact_path"),
        artifactSizeBytes = getLongOrNull("artifact_size_bytes") ?: 0L,
        timestampMs = getLong(getColumnIndexOrThrow("timestamp_ms")),
        sourceRevision = getStringOrNull("source_revision"),
        runId = getStringOrNull("run_id"),
        githubRepository = getStringOrNull("github_repository"),
    )

    private fun Cursor.toChatDraftEntity() = PersistentChatDraftEntity(
        draftKey = getString(getColumnIndexOrThrow("draft_key")),
        projectId = getString(getColumnIndexOrThrow("project_id")),
        conversationId = getString(getColumnIndexOrThrow("conversation_id")),
        mode = getString(getColumnIndexOrThrow("mode")),
        draftText = getStringOrNull("draft_text") ?: "",
        cursorStart = getIntOrNull("cursor_start") ?: 0,
        cursorEnd = getIntOrNull("cursor_end") ?: 0,
        attachments = decodeStringList(getStringOrNull("attachments_json")),
        revision = getLongOrNull("revision") ?: 0L,
        updatedAtMs = getLong(getColumnIndexOrThrow("updated_at_ms")),
    )

    private fun Cursor.toDeveloperPreferenceEntity() = DeveloperPreferenceEntity(
        preferenceId = getString(getColumnIndexOrThrow("preference_id")),
        profileId = getString(getColumnIndexOrThrow("profile_id")),
        ownerId = getString(getColumnIndexOrThrow("owner_id")),
        schemaVersion = getIntOrNull("schema_version") ?: 1,
        category = runCatching { PreferenceCategory.valueOf(getString(getColumnIndexOrThrow("category"))) }
            .getOrDefault(PreferenceCategory.DEVELOPMENT_STYLE),
        key = getString(getColumnIndexOrThrow("pref_key")),
        value = getString(getColumnIndexOrThrow("pref_value")),
        confidenceScore = getDouble(getColumnIndexOrThrow("confidence_score")),
        evidenceCount = getInt(getColumnIndexOrThrow("evidence_count")),
        sourceType = runCatching { PreferenceSourceType.valueOf(getString(getColumnIndexOrThrow("source_type"))) }
            .getOrDefault(PreferenceSourceType.REPEATED_OBSERVATION),
        firstObservedAtMs = getLong(getColumnIndexOrThrow("first_observed_at_ms")),
        lastObservedAtMs = getLong(getColumnIndexOrThrow("last_observed_at_ms")),
        explicitlyConfirmed = getInt(getColumnIndexOrThrow("explicitly_confirmed")) == 1,
        userOverride = getInt(getColumnIndexOrThrow("user_override")) == 1,
        active = getInt(getColumnIndexOrThrow("active")) == 1,
        reviewAfterMs = getLongOrNull("review_after_ms"),
        expiresAtMs = getLongOrNull("expires_at_ms"),
        conflictingValuesObserved = decodeStringList(getStringOrNull("conflicting_values_json")),
        notes = getStringOrNull("notes") ?: "",
    )

    private fun Cursor.toExperienceMemoryEntity() = ExperienceMemoryEntity(
        experienceId = getString(getColumnIndexOrThrow("experience_id")),
        ownerId = getString(getColumnIndexOrThrow("owner_id")),
        sourceProjectId = getString(getColumnIndexOrThrow("source_project_id")),
        sourceTaskId = getStringOrNull("source_task_id"),
        sourceExecutionId = getStringOrNull("source_execution_id"),
        category = runCatching { ExperienceCategory.valueOf(getString(getColumnIndexOrThrow("category"))) }
            .getOrDefault(ExperienceCategory.SOLUTION),
        title = getString(getColumnIndexOrThrow("title")),
        problemDescription = getString(getColumnIndexOrThrow("problem_description")),
        errorSymptoms = getStringOrNull("error_symptoms") ?: "",
        rootCause = getStringOrNull("root_cause") ?: "",
        bugFingerprint = decodeBugFingerprint(getStringOrNull("bug_fingerprint_json")),
        techStack = decodeStringList(getStringOrNull("tech_stack_json")),
        frameworkVersions = decodeStringMap(getStringOrNull("framework_versions_json")),
        relevantSymbols = decodeStringList(getStringOrNull("relevant_symbols_json")),
        diagnosticProcedure = getStringOrNull("diagnostic_procedure") ?: "",
        solution = getStringOrNull("solution") ?: "",
        alternativeSolutions = decodeStringList(getStringOrNull("alternative_solutions_json")),
        failedAttemptDetails = getStringOrNull("failed_attempt_details") ?: "",
        verificationMethod = getStringOrNull("verification_method") ?: "",
        verificationEvidenceRefs = decodeVerificationEvidenceRefs(getStringOrNull("verification_evidence_json")),
        confidenceScore = getDouble(getColumnIndexOrThrow("confidence_score")),
        reusabilityScore = getDouble(getColumnIndexOrThrow("reusability_score")),
        tags = decodeStringList(getStringOrNull("tags_json")),
        contentSha256 = getStringOrNull("content_sha256") ?: "",
        createdAtMs = getLong(getColumnIndexOrThrow("created_at_ms")),
        lastVerifiedAtMs = getLongOrNull("last_verified_at_ms"),
        lastReusedAtMs = getLongOrNull("last_reused_at_ms"),
        reuseCount = getIntOrNull("reuse_count") ?: 0,
        successfulReuseCount = getIntOrNull("successful_reuse_count") ?: 0,
        failedReuseCount = getIntOrNull("failed_reuse_count") ?: 0,
        incompatibleEnvironments = decodeStringList(getStringOrNull("incompatible_envs_json")),
        status = runCatching { KnowledgeStatus.valueOf(getString(getColumnIndexOrThrow("status"))) }
            .getOrDefault(KnowledgeStatus.CANDIDATE),
        supersededByExperienceId = getStringOrNull("superseded_by_experience_id"),
        isDeleted = getIntOrNull("is_deleted") == 1,
    )

    private fun Cursor.toExperienceRevisionEntity() = ExperienceRevisionEntity(
        revisionId = getString(getColumnIndexOrThrow("revision_id")),
        experienceId = getString(getColumnIndexOrThrow("experience_id")),
        previousExperienceId = getStringOrNull("previous_experience_id"),
        revisionNumber = getIntOrNull("revision_number") ?: 1,
        reason = getString(getColumnIndexOrThrow("reason")),
        previousSolutionSummary = getStringOrNull("previous_solution_summary") ?: "",
        newSolutionSummary = getStringOrNull("new_solution_summary") ?: "",
        createdAtMs = getLong(getColumnIndexOrThrow("created_at_ms")),
    )

    private fun Cursor.toKnowledgeReviewEntity() = KnowledgeReviewEntity(
        reviewId = getString(getColumnIndexOrThrow("review_id")),
        experienceId = getString(getColumnIndexOrThrow("experience_id")),
        ownerId = getString(getColumnIndexOrThrow("owner_id")),
        sourceProjectId = getString(getColumnIndexOrThrow("source_project_id")),
        targetProjectId = getString(getColumnIndexOrThrow("target_project_id")),
        targetTaskId = getStringOrNull("target_task_id"),
        decision = runCatching { CrossProjectReviewDecision.valueOf(getString(getColumnIndexOrThrow("decision"))) }
            .getOrDefault(CrossProjectReviewDecision.REQUIRES_HUMAN_REVIEW),
        compatibilityScore = getDouble(getColumnIndexOrThrow("compatibility_score")),
        rationale = getString(getColumnIndexOrThrow("rationale")),
        environmentDifferences = decodeStringList(getStringOrNull("environment_differences_json")),
        reviewerId = getString(getColumnIndexOrThrow("reviewer_id")),
        reviewedAtMs = getLong(getColumnIndexOrThrow("reviewed_at_ms")),
    )

    private fun Cursor.toExperienceReuseEventEntity() = ExperienceReuseEventEntity(
        reuseEventId = getString(getColumnIndexOrThrow("reuse_event_id")),
        experienceId = getString(getColumnIndexOrThrow("experience_id")),
        ownerId = getString(getColumnIndexOrThrow("owner_id")),
        sourceProjectId = getString(getColumnIndexOrThrow("source_project_id")),
        targetProjectId = getString(getColumnIndexOrThrow("target_project_id")),
        targetTaskId = getStringOrNull("target_task_id"),
        requestingAgentId = getString(getColumnIndexOrThrow("requesting_agent_id")),
        succeeded = getInt(getColumnIndexOrThrow("succeeded")) == 1,
        environmentSummary = getStringOrNull("environment_summary") ?: "",
        outcomeNotes = getStringOrNull("outcome_notes") ?: "",
        timestampMs = getLong(getColumnIndexOrThrow("timestamp_ms")),
    )

    private fun Cursor.toLearningEventEntity() = LearningEventEntity(
        eventId = getString(getColumnIndexOrThrow("event_id")),
        ownerId = getString(getColumnIndexOrThrow("owner_id")),
        projectId = getStringOrNull("project_id"),
        taskId = getStringOrNull("task_id"),
        experienceId = getStringOrNull("experience_id"),
        eventType = runCatching { LearningEventType.valueOf(getString(getColumnIndexOrThrow("event_type"))) }
            .getOrDefault(LearningEventType.KNOWLEDGE_DISCOVERED),
        summary = getString(getColumnIndexOrThrow("summary")),
        details = getStringOrNull("details") ?: "",
        timestampMs = getLong(getColumnIndexOrThrow("timestamp_ms")),
    )

    private fun Cursor.toProjectKnowledgePolicyEntity() = ProjectKnowledgePolicyEntity(
        ownerId = getString(getColumnIndexOrThrow("owner_id")),
        projectId = getString(getColumnIndexOrThrow("project_id")),
        learningEnabled = getInt(getColumnIndexOrThrow("learning_enabled")) == 1,
        learningMode = runCatching { LearningMode.valueOf(getString(getColumnIndexOrThrow("learning_mode"))) }
            .getOrDefault(LearningMode.HYBRID),
        crossProjectApprovalMode = runCatching {
            CrossProjectApprovalMode.valueOf(getString(getColumnIndexOrThrow("cross_project_approval_mode")))
        }.getOrDefault(CrossProjectApprovalMode.REVIEW),
        allowCrossProjectExport = getInt(getColumnIndexOrThrow("allow_cross_project_export")) == 1,
        allowCrossProjectImport = getInt(getColumnIndexOrThrow("allow_cross_project_import")) == 1,
        maxExperiencesRetained = getIntOrNull("max_experiences_retained") ?: 500,
        retentionDays = getIntOrNull("retention_days") ?: 365,
        updatedAtMs = getLong(getColumnIndexOrThrow("updated_at_ms")),
    )

    private fun Cursor.toAdaptiveConfigHistoryEntity() = AdaptiveConfigurationHistoryEntity(
        historyId = getString(getColumnIndexOrThrow("history_id")),
        ownerId = getString(getColumnIndexOrThrow("owner_id")),
        projectId = getString(getColumnIndexOrThrow("project_id")),
        preset = runCatching { AdaptiveTaskPreset.valueOf(getString(getColumnIndexOrThrow("preset"))) }
            .getOrDefault(AdaptiveTaskPreset.GENERAL_TASKS),
        mode = runCatching { AdaptiveConfigMode.valueOf(getString(getColumnIndexOrThrow("mode"))) }
            .getOrDefault(AdaptiveConfigMode.AUTO),
        configSnapshotJson = getStringOrNull("config_snapshot_json") ?: "{}",
        reason = getString(getColumnIndexOrThrow("reason")),
        applied = getInt(getColumnIndexOrThrow("applied")) == 1,
        rolledBack = getInt(getColumnIndexOrThrow("rolled_back")) == 1,
        timestampMs = getLong(getColumnIndexOrThrow("timestamp_ms")),
    )

    private fun encodeBugFingerprint(fp: BugFingerprint): String {
        val env = JSONObject()
            .put("language", fp.environment.language)
            .put("framework", fp.environment.framework)
            .put("frameworkVersion", fp.environment.frameworkVersion)
            .put("dependencyVersions", JSONObject(fp.environment.dependencyVersions))
            .put("runtimeEnvironment", fp.environment.runtimeEnvironment)
            .put("operatingSystem", fp.environment.operatingSystem)
            .put("buildTool", fp.environment.buildTool)
            .put("apiOrProtocol", fp.environment.apiOrProtocol)
            .put("affectedComponent", fp.environment.affectedComponent)
        return JSONObject()
            .put("exceptionType", fp.exceptionType)
            .put("errorCode", fp.errorCode)
            .put("normalizedErrorMessage", fp.normalizedErrorMessage)
            .put("stackTraceSignature", fp.stackTraceSignature)
            .put("failingOperation", fp.failingOperation)
            .put("fingerprintSha256", fp.fingerprintSha256)
            .put("environment", env)
            .toString()
    }

    private fun decodeBugFingerprint(json: String?): BugFingerprint {
        if (json.isNullOrBlank()) return BugFingerprint()
        return runCatching {
            val o = JSONObject(json)
            val envObj = o.optJSONObject("environment")
            val env = if (envObj != null) {
                EnvironmentFingerprint(
                    language = envObj.optString("language"),
                    framework = envObj.optString("framework"),
                    frameworkVersion = envObj.optString("frameworkVersion"),
                    dependencyVersions = decodeStringMap(envObj.optJSONObject("dependencyVersions")?.toString()),
                    runtimeEnvironment = envObj.optString("runtimeEnvironment"),
                    operatingSystem = envObj.optString("operatingSystem"),
                    buildTool = envObj.optString("buildTool"),
                    apiOrProtocol = envObj.optString("apiOrProtocol"),
                    affectedComponent = envObj.optString("affectedComponent"),
                )
            } else EnvironmentFingerprint()
            BugFingerprint(
                exceptionType = o.optString("exceptionType"),
                errorCode = o.optString("errorCode"),
                normalizedErrorMessage = o.optString("normalizedErrorMessage"),
                stackTraceSignature = o.optString("stackTraceSignature"),
                failingOperation = o.optString("failingOperation"),
                environment = env,
                fingerprintSha256 = o.optString("fingerprintSha256"),
            )
        }.getOrDefault(BugFingerprint())
    }

    private fun encodeVerificationEvidenceRefs(refs: List<VerificationEvidenceRef>): String {
        val arr = JSONArray()
        refs.forEach { r ->
            arr.put(
                JSONObject()
                    .put("evidenceId", r.evidenceId)
                    .put("evidenceType", r.evidenceType)
                    .put("passed", r.passed)
                    .put("summary", SecretSanitizer.sanitize(r.summary))
                    .put("exitCode", r.exitCode ?: JSONObject.NULL)
                    .put("timestampMs", r.timestampMs),
            )
        }
        return arr.toString()
    }

    private fun decodeVerificationEvidenceRefs(json: String?): List<VerificationEvidenceRef> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        VerificationEvidenceRef(
                            evidenceId = o.optString("evidenceId"),
                            evidenceType = o.optString("evidenceType"),
                            passed = o.optBoolean("passed", false),
                            summary = o.optString("summary"),
                            exitCode = if (o.isNull("exitCode")) null else o.optInt("exitCode"),
                            timestampMs = o.optLong("timestampMs", 0L),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun Cursor.getStringOrNull(col: String): String? {
        val idx = getColumnIndex(col)
        return if (idx >= 0 && !isNull(idx)) getString(idx) else null
    }

    private fun Cursor.getIntOrNull(col: String): Int? {
        val idx = getColumnIndex(col)
        return if (idx >= 0 && !isNull(idx)) getInt(idx) else null
    }

    private fun Cursor.getLongOrNull(col: String): Long? {
        val idx = getColumnIndex(col)
        return if (idx >= 0 && !isNull(idx)) getLong(idx) else null
    }

    private fun encodeStringList(list: List<String>): String = JSONArray(list).toString()

    private fun decodeStringList(json: String?): List<String> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
        }.getOrDefault(emptyList())
    }

    private fun encodeStringMap(map: Map<String, String>): String {
        val obj = JSONObject()
        map.forEach { (k, v) -> obj.put(k, v) }
        return obj.toString()
    }

    private fun decodeStringMap(json: String?): Map<String, String> {
        if (json.isNullOrBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(json)
            val result = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                result[k] = obj.optString(k)
            }
            result
        }.getOrDefault(emptyMap())
    }

    private fun encodeBudget(cfg: BudgetConfiguration): String = JSONObject()
        .put("maxTaskBudgetUsd", cfg.maxTaskBudgetUsd)
        .put("dailyBudgetUsd", cfg.dailyBudgetUsd)
        .put("autoPauseOnBudgetExceeded", cfg.autoPauseOnBudgetExceeded)
        .put("maxParallelAgents", cfg.maxParallelAgents)
        .put("maxParallelTasks", cfg.maxParallelTasks)
        .toString()

    private fun decodeBudget(json: String?): BudgetConfiguration {
        if (json.isNullOrBlank()) return BudgetConfiguration()
        return runCatching {
            val obj = JSONObject(json)
            BudgetConfiguration(
                maxTaskBudgetUsd = obj.optDouble("maxTaskBudgetUsd", 10.0),
                dailyBudgetUsd = obj.optDouble("dailyBudgetUsd", 25.0),
                autoPauseOnBudgetExceeded = obj.optBoolean("autoPauseOnBudgetExceeded", true),
                maxParallelAgents = obj.optInt("maxParallelAgents", 2),
                maxParallelTasks = obj.optInt("maxParallelTasks", 2),
            )
        }.getOrDefault(BudgetConfiguration())
    }

    private fun encodeCriteria(c: TaskCompletionCriteria): String = JSONObject()
        .put("requireBuildPass", c.requireBuildPass)
        .put("requireTestsPass", c.requireTestsPass)
        .put("requireReviewerApproval", c.requireReviewerApproval)
        .put("requireDeliverableVerification", c.requireDeliverableVerification)
        .put("acceptanceChecks", JSONArray(c.acceptanceChecks))
        .toString()

    private fun decodeCriteria(json: String?): TaskCompletionCriteria {
        if (json.isNullOrBlank()) return TaskCompletionCriteria()
        return runCatching {
            val obj = JSONObject(json)
            val arr = obj.optJSONArray("acceptanceChecks")
            val checks = buildList {
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val s = arr.optString(i)
                        if (s.isNotBlank()) add(s)
                    }
                }
            }
            TaskCompletionCriteria(
                requireBuildPass = obj.optBoolean("requireBuildPass", false),
                requireTestsPass = obj.optBoolean("requireTestsPass", true),
                requireReviewerApproval = obj.optBoolean("requireReviewerApproval", true),
                requireDeliverableVerification = obj.optBoolean("requireDeliverableVerification", true),
                acceptanceChecks = checks,
            )
        }.getOrDefault(TaskCompletionCriteria())
    }
}
