#!/usr/bin/env bash

base64 -i conf/services.json -o conf/services.b64 -b 76

echo "Encoded services.json to services.b64"
echo "Please delete the services.json file when raising a PR to avoid committing it"