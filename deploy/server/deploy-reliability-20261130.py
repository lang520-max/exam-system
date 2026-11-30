import datetime
import fcntl
import gzip
import hashlib
import json
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import sys
import tempfile
import time
from urllib.request import urlopen
from zipfile import ZIP_DEFLATED, ZipFile

os.umask(0o077)
app = Path('/opt/exam-system')
live = app / 'app.jar'
release = Path(__file__).resolve().parent
base = 'aab238b46cbc3548bf6348e41099438ad5605b35a771de5dc9f8ba658d09d45d'
prefix = 'BOOT-INF/classes/'
db = 'exam_system'


def sql(statement, database=None):
    command = ['mysql', '--default-character-set=utf8mb4', '-NB']
    if database:
        command.append(database)
    return subprocess.check_output(command, input=statement, encoding='utf8').strip()


def digest(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def dump(path):
    command = ['mysqldump', '--single-transaction', '--quick', '--hex-blob',
               '--set-gtid-purged=OFF', '--no-tablespaces', db]
    with gzip.open(path, 'wb') as stream:
        with subprocess.Popen(command, stdout=subprocess.PIPE) as process:
            shutil.copyfileobj(process.stdout, stream)
            assert process.wait() == 0


def fingerprint(database):
    parts = (
        'SELECT id,exam_id,user_id,status,score,start_time,end_time FROM exam_record ORDER BY id',
        'SELECT id,record_id,question_id,SHA2(answer,256),score,is_correct,graded_by FROM student_answer ORDER BY id',
        'SELECT id,record_id,question_id,SHA2(image_data,256) FROM answer_image ORDER BY id',
        'SELECT e.id,j.position,j.qid,j.score FROM exam e JOIN JSON_TABLE(e.question_snapshot,'
        """'$[*]' COLUMNS(position FOR ORDINALITY, qid BIGINT PATH '$.questionId', score DECIMAL(16,2) PATH '$.score')) """
        'j ORDER BY e.id,j.position',
    )
    return [hashlib.sha256(sql(part, database).encode()).hexdigest() for part in parts]


def ready(url, attempts, process=None):
    for _ in range(attempts):
        if process and process.poll() is not None:
            raise RuntimeError('Staging app stopped; see staging.log')
        try:
            with urlopen(url, timeout=3) as response:
                if json.load(response)['status'] == 'UP':
                    return
        except (OSError, ValueError):
            pass
        time.sleep(1)
    raise RuntimeError('Health check timed out')


def build(candidate):
    assert digest(live) == base
    with ZipFile(live) as original, ZipFile(release/'overlay.zip') as overlay, ZipFile(candidate,'w') as out:
        changed = {prefix+n: overlay.read(n) for n in overlay.namelist()}
        for item in original.infolist():
            name = item.filename
            out.writestr(item, changed.pop(name) if name in changed else original.read(name))
        for name, data in changed.items():
            out.writestr(name, data, compress_type=ZIP_DEFLATED)
    with ZipFile(candidate) as out:
        assert not out.testzip()


def stage(candidate):
    build(candidate)
    backup = release/'stage-restore.sql.gz'
    dump(backup)
    suffix = secrets.token_hex(5)
    staging = 'exam_rel_' + suffix
    user = 'erel_' + suffix
    password = secrets.token_hex(24)
    process = None
    sql('CREATE DATABASE '+staging+' CHARACTER SET utf8mb4')
    try:
        with gzip.open(backup,'rb') as source:
            with subprocess.Popen(['mysql','--default-character-set=utf8mb4',staging],stdin=subprocess.PIPE) as imp:
                shutil.copyfileobj(source,imp.stdin)
                imp.stdin.close()
                assert imp.wait() == 0
        before = fingerprint(staging)
        sql(f"CREATE USER '{user}'@'127.0.0.1' IDENTIFIED BY '{password}'; "
            f"GRANT ALL PRIVILEGES ON {staging}.* TO '{user}'@'127.0.0.1'")
        java = next(line.split('=',1)[1].strip().strip('"\x27') for line in
                    Path('/etc/exam-system/java.env').read_text().splitlines() if line.startswith('JAVA_BIN='))
        stage_env = {k: os.environ[k] for k in ('PATH','LANG','TZ') if k in os.environ}
        stage_env.update(SPRING_DATASOURCE_USERNAME=user, SPRING_DATASOURCE_PASSWORD=password,
                         DB_PASSWORD=password, JWT_SECRET=secrets.token_urlsafe(48))
        args = [java,'-Xms32m','-Xmx210m','-XX:MaxMetaspaceSize=140m','-jar',str(candidate),
                '--spring.profiles.active=prod','--server.address=127.0.0.1','--server.port=18173',
                '--spring.sql.init.mode=never',
                f'--spring.datasource.url=jdbc:mysql://127.0.0.1:3306/{staging}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai',
                '--app.redis.enabled=false','--app.rabbitmq.enabled=false','--app.websocket.enabled=false',
                '--spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration',
                '--app.exam.scheduling-enabled=false','--app.face.enabled=false','--app.ai.enabled=false',
                '--learning.enabled=true','--learning.scheduling-enabled=false','--learning.ai.enabled=false']
        with (release/'staging.log').open('wb') as out:
            process = subprocess.Popen(args,env=stage_env,stdout=out,stderr=out,stdin=subprocess.DEVNULL)
        ready('http://127.0.0.1:18173/actuator/health',75,process)
        assert sql("SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1",staging) == '13'
        assert before == fingerprint(staging), 'Saved grades, answers or question order changed'
        check = """SELECT COUNT(*) FROM exam JOIN JSON_TABLE(question_snapshot,'$[*]'
                     COLUMNS(frozen INT EXISTS PATH '$.question')) j WHERE status=1 AND j.frozen=0"""
        assert sql(check,staging)=='0', 'Published questions missing frozen version'
        (release/'stage.json').write_text(json.dumps({'candidate':digest(candidate),'mysql':13,'savedDataVerified':True}))
        print('Isolated MySQL restore, Flyway V11-V13, and saved data checks passed',flush=True)
    finally:
        if process and process.poll() is None:
            process.terminate()
            try: process.wait(timeout=20)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()
        sql(f"DROP DATABASE IF EXISTS {staging}; DROP USER IF EXISTS '{user}'@'127.0.0.1'")
        backup.unlink(missing_ok=True)


def install(source):
    attrs=live.stat()
    fd,name=tempfile.mkstemp(dir=app,prefix='.exam-reliability-')
    os.close(fd)
    temp=Path(name)
    try:
        shutil.copyfile(source,temp)
        os.chown(temp,attrs.st_uid,attrs.st_gid)
        temp.chmod(attrs.st_mode & 0o777)
        os.replace(temp,live)
    finally:
        temp.unlink(missing_ok=True)


def deploy(candidate):
    assert digest(live)==base
    assert json.loads((release/'stage.json').read_text())['candidate']==digest(candidate)
    backup=app/'backups'/datetime.datetime.now().strftime('exam-reliability-%Y%m%d-%H%M%S')
    backup.mkdir()
    shutil.copyfile(live,backup/'app.jar')
    dump(backup/'database.sql.gz')
    assert sql('SELECT COUNT(*) FROM exam_record WHERE status=0',db)=='0', 'Active exam; defer restart'
    before=fingerprint(db)
    install(candidate)
    try:
        subprocess.run(['systemctl','restart','exam-system'],check=True,timeout=60)
        ready('http://127.0.0.1:8080/actuator/health',70)
        ready('https://kailang.online/health',10)
        assert sql("SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1",db)=='13'
        assert before == fingerprint(db), 'Verify live record changes'
    except BaseException:
        install(backup/'app.jar')
        subprocess.run(['systemctl','restart','exam-system'],check=True,timeout=60)
        ready('http://127.0.0.1:8080/actuator/health',70)
        raise
    print(json.dumps({'sha256':digest(live),'backup':str(backup),'migration':13,'health':'UP'}),flush=True)


if __name__=='__main__':
    candidate=release/'candidate.jar'
    if sys.argv[1]=='stage':
        stage(candidate)
    elif sys.argv[1]=='deploy':
        with (app/'question-import.lock').open('a') as lock:
            fcntl.flock(lock,fcntl.LOCK_EX)
            deploy(candidate)
    else:
        raise SystemExit('Expected stage or deploy')
