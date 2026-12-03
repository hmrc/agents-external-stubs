#!/usr/bin/env bash

base64 -d -i conf/services.b64 -o conf/services.json

echo "Decoded services.b64 to services.json"
echo "Encode the file back to base64 with the following command: ./encode_services.sh"