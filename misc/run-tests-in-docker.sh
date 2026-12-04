#!/bin/bash

set +e
./gradlew --stop

set -e

make init

testclasses=`cat test/src/test/java/io/vproxy/test/VSuite.java | grep '\bTest' | cut -d '.' -f 1 | xargs`
image="vproxyio/test:latest"

docker pull "$image"

id=`docker run --rm "$image" uuid 2>/dev/null | cut -d '-' -f 1`
echo "random id: \`$id'"
name="vproxy-test-$id"

docker run -d --privileged --net=host -v `pwd`:/vproxy-2 --name "$name" "$image" /bin/bash -c 'sleep infinity'

docker exec "$name" /bin/bash -c 'cp -r /vproxy-2/* /vproxy/'

docker exec "$name" make clean quiche-probe vfdposix
docker exec "$name" /bin/bash ./misc/quiche/build.sh --interop
target=`docker exec "$name" rustc +1.88.0 -vV | tr -d '\r' | awk '/^host:/ { print $2 }'`
quiche_args="-Dvfd=posix -Dvproxy.test.quiche.required=true -Dvproxy.test.quiche.apps=build/quiche/$target/target/$target/release"

for cls in $testclasses
do
	echo "running $cls"
	docker kill "$name"
	docker start "$name"
	set +e
	docker exec "$name" ./gradlew runSingleTest -Dcase="$cls" $quiche_args --no-daemon
	exit_code="$?"
	if [ "$exit_code" != "0" ]
	then
		docker kill "$name"
		docker rm "$name"
		exit $exit_code
	fi
	set -e
done

docker kill "$name"
docker start "$name"
set +e
docker exec "$name" ./gradlew runSingleTest -Dcase="CI" $quiche_args --no-daemon
exit_code="$?"
if [ "$exit_code" != "0" ]
then
	docker kill "$name"
	docker rm "$name"
	exit $exit_code
fi
set -e

docker kill "$name"
docker start "$name"
set +e
docker exec "$name" ./gradlew runPanamaTest --no-daemon
exit_code="$?"
if [ "$exit_code" != "0" ]
then
	docker kill "$name"
	docker rm "$name"
	exit "$exit_code"
fi
set -e

docker kill "$name"
docker rm "$name"

echo "done"
