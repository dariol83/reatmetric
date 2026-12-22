/*
 * Copyright (c)  2024 Dario Lucia (https://www.dariolucia.eu)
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

package eu.dariolucia.reatmetric.driver.snmp.configuration;

import jakarta.xml.bind.annotation.*;

import java.io.FileInputStream;
import java.io.IOException;

@XmlAccessorType(XmlAccessType.FIELD)
public class SnmpDevice {

    @XmlAttribute(name = "name", required = true)
    private String name;

    @XmlAttribute(name = "connection-string", required = true)
    private String connectionString; // example: udp:192.168.0.1/161

    @XmlAttribute(name = "timeout")
    private int timeout = 2000; // in ms

    @XmlAttribute(name = "retries")
    private int retries = 2;

    @XmlAttribute(name = "set-retries")
    private int setRetries = 0;

    @XmlAttribute(name = "set-timeout")
    private Integer setTimeout;

    @XmlAttribute(name = "community")
    private String community = "public";

    @XmlAttribute(name = "version")
    private SnmpVersionEnum version = SnmpVersionEnum.V2;

    @XmlAttribute(name = "report-alarm")
    private ReportAlarmMode reportAlarm = ReportAlarmMode.PER_GROUP;

    @XmlAttribute(name = "path", required = true)
    private String path;

    @XmlElement(name="configuration", required = true)
    private String configuration;

    @XmlElement(name="set-command")
    private SetCommandConfiguration setCommandConfiguration;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getConnectionString() {
        return connectionString;
    }

    public void setConnectionString(String connectionString) {
        this.connectionString = connectionString;
    }

    public String getCommunity() {
        return community;
    }

    public void setCommunity(String community) {
        this.community = community;
    }

    public SnmpVersionEnum getVersion() {
        return version;
    }

    public void setVersion(SnmpVersionEnum version) {
        this.version = version;
    }

    public String getPath() {
        return path;
    }

    public void setPath(String path) {
        this.path = path;
    }

    public String getConfiguration() {
        return configuration;
    }

    public void setConfiguration(String configuration) {
        this.configuration = configuration;
    }

    public SetCommandConfiguration getSetCommandConfiguration() {
        return setCommandConfiguration;
    }

    public void setSetCommandConfiguration(SetCommandConfiguration setCommandConfiguration) {
        this.setCommandConfiguration = setCommandConfiguration;
    }

    public int getTimeout() {
        return timeout;
    }

    public void setTimeout(int timeout) {
        this.timeout = timeout;
    }

    public int getRetries() {
        return retries;
    }

    public void setRetries(int retries) {
        this.retries = retries;
    }

    public ReportAlarmMode getReportAlarm() {
        return reportAlarm;
    }

    public void setReportAlarm(ReportAlarmMode reportAlarm) {
        this.reportAlarm = reportAlarm;
    }

    public int getSetRetries() {
        return setRetries;
    }

    public void setSetRetries(int setRetries) {
        this.setRetries = setRetries;
    }

    public int getSetTimeout() {
        return setTimeout == null ? timeout : setTimeout;
    }

    public void setSetTimeout(int setTimeout) {
        this.setTimeout = setTimeout;
    }

    @XmlTransient
    private SnmpDeviceConfiguration deviceConfiguration = null;

    public void initialise() throws IOException {
        try (FileInputStream input = new FileInputStream(getConfiguration())) {
            this.deviceConfiguration = SnmpDeviceConfiguration.load(input);
        } catch (IOException e) {
            throw new IOException("Cannot initialise SNMP device " + getName() + " from " + getConfiguration(), e);
        }
    }

    public SnmpDeviceConfiguration getDeviceConfiguration() {
        return deviceConfiguration;
    }
}
