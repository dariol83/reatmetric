/*
 * Copyright (c)  2026 Dario Lucia (https://www.dariolucia.eu)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *           http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

package eu.dariolucia.reatmetric.persist.cli;

import eu.dariolucia.reatmetric.api.archive.IArchive;
import eu.dariolucia.reatmetric.api.archive.exceptions.ArchiveException;
import eu.dariolucia.reatmetric.api.common.RetrievalDirection;
import eu.dariolucia.reatmetric.api.rawdata.IRawDataArchive;
import eu.dariolucia.reatmetric.api.rawdata.RawData;
import eu.dariolucia.reatmetric.api.rawdata.RawDataFilter;
import eu.dariolucia.reatmetric.api.value.StringUtil;
import eu.dariolucia.reatmetric.persist.ArchiveFactory;

import java.io.*;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalUnit;
import java.util.*;

public class RawDataExporter {

    private final static String ARG_ARCHIVE_LOCATION = "location"; // Mandatory, path to the archive (without extension)
    private final static String ARG_OUTPUT = "output"; // Mandatory, location of the output file
    private final static String ARG_OUTPUT_FORMAT = "format"; // text or bin: default bin
    private final static String ARG_TYPE = "type"; // Comma-separated list of types to export. Default: null (all types)
    private final static String ARG_START_TIME = "start"; // Start time. Default: null (from beginning)
    private final static String ARG_END_TIME = "end"; // End time. Default: null (to end)

    private static final String ARG_PREFIX = "--";
    private static final String ARG_SEPARATOR = "=";

    public static void main(String[] args) throws ArchiveException, IOException {
        // Extract --<ARG KEY>=<ARG VALUE> into a map
        Map<String, String> arguments = toArgMap(args);
        if(!arguments.containsKey(ARG_ARCHIVE_LOCATION)) {
            throw new IllegalArgumentException("Mandatory option missing: " + ARG_ARCHIVE_LOCATION);
        }
        if(!arguments.containsKey(ARG_OUTPUT)) {
            throw new IllegalArgumentException("Mandatory option missing: " + ARG_ARCHIVE_LOCATION);
        }
        ArchiveFactory af = new ArchiveFactory();
        IArchive archive = af.buildArchive(arguments.get(ARG_ARCHIVE_LOCATION));
        archive.connect();
        IRawDataArchive rawDataArchive = archive.getArchive(IRawDataArchive.class);
        // Prepare file export
        File outputFile = new File(arguments.get(ARG_OUTPUT));
        if(outputFile.exists()) {
            if(!outputFile.delete()) {
                throw new IOException("Cannot delete output file: " + outputFile.getAbsolutePath());
            }
        }
        if(!outputFile.createNewFile()) {
            throw new IOException("Cannot create output file: " + outputFile.getAbsolutePath());
        }
        PrintStream ps = new PrintStream(new FileOutputStream(outputFile));
        boolean text = arguments.containsKey(ARG_OUTPUT_FORMAT) && arguments.get(ARG_OUTPUT_FORMAT).equals("text");
        Instant startTime = arguments.containsKey(ARG_START_TIME) ? Instant.parse(arguments.get(ARG_START_TIME)) : Instant.EPOCH;
        Instant endTime = arguments.containsKey(ARG_END_TIME) ? Instant.parse(arguments.get(ARG_END_TIME)) : Instant.EPOCH.plus(365L * 100, ChronoUnit.DAYS);
        Instant cursorTime = startTime;
        RawData lastRawData = null;
        RawDataFilter filter = new RawDataFilter(true, null, null, arguments.containsKey(ARG_TYPE) ? toTypeList(arguments.get(ARG_TYPE)) : null, null, null);
        // Now retrieve 100 records at time
        while(cursorTime.isBefore(endTime)) {
            List<RawData> retrieved;
            if(lastRawData == null) {
                retrieved = rawDataArchive.retrieve(cursorTime, 100, RetrievalDirection.TO_FUTURE, filter);
            } else {
                retrieved = rawDataArchive.retrieve(lastRawData, 100, RetrievalDirection.TO_FUTURE, filter);
            }
            if(!retrieved.isEmpty()) {
                lastRawData = retrieved.getLast();
                cursorTime = lastRawData.getGenerationTime();
            } else {
                // Nothing more to export, break
                break;
            }
            // Export the data
            for(RawData rawData : retrieved) {
                if(text) {
                    ps.println(StringUtil.toHexDump(rawData.getContents()));
                } else {
                    ps.write(rawData.getContents());
                }
            }
        }
        // Cleanup
        ps.close();
        archive.dispose();
    }

    private static Collection<String> toTypeList(String s) {
        return Arrays.asList(s.split(",", -1));
    }

    private static Map<String, String> toArgMap(String[] args) {
        Map<String, String> map = new HashMap<>();
        for(String arg : args) {
            if(!arg.startsWith(ARG_PREFIX)) {
                throw new IllegalArgumentException("Option not recognised: " + arg);
            }
            if(!arg.contains(ARG_SEPARATOR)) {
                throw new IllegalArgumentException("Option not recognised: " + arg);
            }
            String key =  arg.substring(ARG_PREFIX.length(), arg.indexOf(ARG_SEPARATOR));
            String value = arg.substring(arg.indexOf(ARG_SEPARATOR) + 1).replace("__", " ");
            map.put(key, value);
        }
        return map;
    }
}
