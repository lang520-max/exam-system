import fcntl
import gzip
import json
from pathlib import Path
import shutil
import subprocess
import sys

from datetime import datetime

DATABASE = 'exam_system'
MATH = {1014: 4510, 1035: 4529, 1047: 4513, 1096: 4517, 1097: 4518}
ENGLISH = {1104: 1693, 1112: 1164, 1198: '@passive', 1199: '@deduction'}
NEW_QUESTIONS = {
    'passive': ('把下列句子改为被动语态：The technicians have already repaired the elevator.',
                'The elevator has already been repaired (by the technicians).',
                '宾语 The elevator 改作主语。现在完成时的被动语态为 has been repaired。'
                'already 放在 has 之后。施事短语 by the technicians 可以省略。'),
    'deduction': ('从语法和句意两方面说明差别。① Mia must be at the library. ② Mia can’t be at the library.',
                  '① Mia 一定在图书馆，must be 表示把握很大的肯定推测。'
                  '② Mia 不可能在图书馆，can’t be 表示把握很大的否定推测。两句都推测现在的位置。',
                  'must be 在这里表达根据线索作出的肯定推测。can’t be 表达根据线索排除可能性。'
                  'mustn’t 通常表达禁止，在这一语境下不能替换 can’t。')
}


def sql(statement):
    return subprocess.check_output(['mysql', '--default-character-set=utf8mb4', '--raw', '-NB', DATABASE],
                                   input=statement, encoding='utf8').strip()


def literal(text):
    return f"CONVERT(UNHEX('{text.encode('utf8').hex()}') USING utf8mb4)"


def paper_snapshot(exam):
    raw = sql(f'SELECT question_snapshot FROM exam WHERE id={exam} AND status=1')
    if not raw:
        raise RuntimeError('Expected active source paper')
    return raw


def snapshot_sql(var, snapshot, replacements):
    migrated = f"SET {var}={literal(json.dumps(snapshot,ensure_ascii=False,separators=(',', ':')))};"
    for index, item in enumerate(snapshot):
        old = item['questionId']
        if old not in replacements:
            continue
        new = replacements[old]
        path = f"'$[{index}]'"
        question = (f"(SELECT JSON_OBJECT('id', q.id, 'bankId', q.bank_id, 'type', q.type, "
                    f"'difficulty', q.difficulty, 'content', q.content, 'options', CAST(q.options AS CHAR), "
                    f"'answer', q.answer, 'analysis', q.analysis, 'category', q.category, 'status', q.status) "
                    f"FROM question q WHERE q.id={new})")
        points = f"CAST(JSON_UNQUOTE(JSON_EXTRACT({var}, '$[{index}].score')) AS DECIMAL(16,2))"
        migrated += (f"SET {var}=JSON_SET({var}, {path}, "
                     f"JSON_OBJECT('questionId', {new}, 'score', {points}, 'question', {question}));")
    return migrated


with Path('/opt/exam-system/question-import.lock').open('a') as lock:
    fcntl.flock(lock,fcntl.LOCK_EX)
    snapshots = {}
    for exam, replacements in ((101,MATH),(102,ENGLISH)):
        raw = paper_snapshot(exam)
        snapshot = json.loads(raw)
        snapshots[exam] = snapshot
        assert all(item.get('question') for item in snapshot)
        ids = [item['questionId'] for item in snapshot]
        assert set(replacements).issubset(ids)
        new_ids = set(new for new in replacements.values() if isinstance(new, int))
        assert new_ids.isdisjoint(ids)
        for old, new in replacements.items():
            if isinstance(new, int):
                assert sql(f"SELECT COUNT(*) FROM question old JOIN question new ON new.id={new} "
                           f"WHERE old.id={old} AND old.bank_id=new.bank_id AND old.type=new.type AND new.status=1") == '1'
    assert sql('SELECT COUNT(*) FROM exam_record WHERE exam_id IN (101,102) AND status=0') == '0'
    if '--apply' not in sys.argv:
        print('Validated both source papers, replacement types, banks and duplicate checks.')
        raise SystemExit(0)
    backup=Path('/opt/exam-system/backups')/datetime.now().strftime('special-paper-revisions-%Y%m%d-%H%M%S')
    backup.mkdir(mode=0o700)
    with gzip.open(backup/'exam-system.sql.gz','wb') as out:
        with subprocess.Popen(['mysqldump','--single-transaction','--quick','--hex-blob',
                               '--set-gtid-purged=OFF','--no-tablespaces',DATABASE],stdout=subprocess.PIPE) as proc:
            shutil.copyfileobj(proc.stdout,out)
            assert proc.wait()==0
    statements=['START TRANSACTION;']
    for key, old in (('passive',1198),('deduction',1199)):
        content,answer,analysis=map(literal,NEW_QUESTIONS[key])
        statements.append(f"""
INSERT INTO question (bank_id,type,difficulty,content,answer,analysis,score,category,status,created_by)
SELECT bank_id,type,difficulty,{content},{answer},{analysis},score,category,1,created_by FROM question WHERE id={old};
SET @{key}=LAST_INSERT_ID();
""")
    for exam, snapshot, replacements in ((101,snapshots[101],MATH),(102,snapshots[102],ENGLISH)):
        statements.append(snapshot_sql('@revised',snapshot,replacements))
        statements.append(f"""
INSERT INTO exam(title,description,bank_id,duration,total_score,pass_score,question_snapshot,paper_type,status,created_by,face_verification_required)
SELECT CONCAT(title, {literal('（修订版）')}),description,bank_id,duration,total_score,pass_score,@revised,paper_type,1,created_by,face_verification_required
FROM exam WHERE id={exam} AND status=1;
SET @paper_{exam}=LAST_INSERT_ID();
UPDATE exam SET status=2,end_time=COALESCE(end_time,NOW())
WHERE id={exam} AND status=1;
""")
    statements.append('COMMIT; SELECT @paper_101,@paper_102;')
    out=sql('\n'.join(statements))
    revisions=out.split('\t')
    assert len(revisions)==2 and all(x.isdigit() for x in revisions)
    ids=','.join(revisions)
    check=f"""SELECT COUNT(*),SUM(q.status<>1) FROM exam e
JOIN JSON_TABLE(e.question_snapshot,'$[*]' COLUMNS(qid BIGINT PATH '$.questionId')) j
JOIN question q ON q.id=j.qid WHERE e.id IN ({ids})"""
    assert sql(check)=='44\t0'
    print(json.dumps({'archive':[101,102],'revised':revisions,'backup':str(backup)},ensure_ascii=False))
