#!/usr/bin/env bash
set -euo pipefail
REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
python3 - "$REPO_ROOT" <<'CHECK'
import json, os, pathlib, subprocess, sys, tempfile
root=pathlib.Path(sys.argv[1])
# Fixed non-production fixture values; no service is started by compose config.
env={**os.environ,
    'DSHHUB_OBJECT_STORAGE_ROOT_USER':'fixture-storage-admin',
    'DSHHUB_OBJECT_STORAGE_ROOT_PASSWORD':'fixture-storage-admin-secret',
    'DSHHUB_STORAGE_PROVIDER':'s3',
    'DSHHUB_STORAGE_S3_ACCESS_KEY':'fixture-business-user',
    'DSHHUB_STORAGE_S3_SECRET_KEY':'fixture-business-secret',
    'DSHHUB_STORAGE_S3_PUBLIC_ENDPOINT':'https://storage.example.test',
    'DSHHUB_DOWNLOAD_ANON_COOKIE_SECRET':'fixture-download-secret-at-least-32-characters'}
for key in ['RUSTFS_IMAGE','SILO_IMAGE']:
    env.pop(key,None)
with tempfile.TemporaryDirectory() as work:
    config=pathlib.Path(work)/'fixture.env'
    config.touch()
    for product in ['rustfs','silo','external']:
        command=[str(root/'scripts/storage-compose.sh'),'--storage',product,'--env-file',str(config),
                 '--project-name','storage-render-contract','--','config','--format','json']
        data=json.loads(subprocess.check_output(command,cwd=root,env=env))
        services=data['services']
        server=services['server']['environment']
        assert server['DSHHUB_STORAGE_S3_ACCESS_KEY']=='fixture-business-user'
        assert server['DSHHUB_STORAGE_S3_SECRET_KEY']=='fixture-business-secret'
        assert 'fixture-storage-admin-secret' not in json.dumps(server)
        assert not any('ROOT_PASSWORD' in key or 'ROOT_USER' in key for key in server)
        if product=='external':
            assert 'object-storage' not in services and 'object-storage-permissions' not in services
            continue
        storage=services['object-storage']
        assert '@sha256:' in storage['image'] and len(storage['image'].rsplit(':',1)[1])==64
        assert server['DSHHUB_STORAGE_PROVIDER']=='s3'
        assert server['DSHHUB_STORAGE_S3_ENDPOINT']=='http://object-storage:9000'
        assert server['DSHHUB_STORAGE_S3_FORCE_PATH_STYLE']=='true'
        assert server['DSHHUB_STORAGE_S3_AUTO_CREATE_BUCKET']=='false'
        assert storage['volumes'][0]['source']==product+'_data'
        other='silo_data' if product=='rustfs' else 'rustfs_data'
        assert other not in data['volumes']
        assert services['server']['depends_on']['object-storage']['condition']=='service_healthy'
        if product=='rustfs':
            initializer=services['object-storage-permissions']
            assert initializer['network_mode']=='none' and initializer['read_only']
            assert initializer['entrypoint']==['chown','10001:10001','/data']
            assert 'environment' not in initializer or not initializer['environment']
print('Storage Compose rendering, isolated volumes, and business credentials tests passed')
CHECK
