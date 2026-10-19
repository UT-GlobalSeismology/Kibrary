package io.github.kensuke1984.kibrary.entrance;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import io.github.kensuke1984.kibrary.external.ExternalProcess;
import io.github.kensuke1984.kibrary.external.SAC;
import io.github.kensuke1984.kibrary.util.EventFolder;
import io.github.kensuke1984.kibrary.util.MathAid;
import io.github.kensuke1984.kibrary.util.earth.FullPosition;
import io.github.kensuke1984.kibrary.util.globalcmt.GlobalCMTAccess;
import io.github.kensuke1984.kibrary.util.sac.SACHeaderEnum;
import io.github.kensuke1984.kibrary.util.sac.SACUtil;

/**
 * Class for downloading mseed file, opening it, and downloading necessary metadata for a given event.
 * Information about the station and event is written into the header.
 * <p>
 * Note that the convention of resulting SAC file names will be formatted as:
 * <ul>
 * <li> MSEED style: "IU.MAJO.00.BH2.M.2014.202.14.44.00.000.SAC" </li>
 * </ul>
 * <p>
 * This class requires that mseed2sac (or rdseed in case of full seed files) exists in your PATH.
 * The software
 * <a href=https://ds.iris.edu/ds/nodes/dmc/software/downloads/mseed2sac/>mseed2sac</a>
 * can be found at IRIS.
 * <p>
 * Additionally, xml2resp (which is included in the evalresp package) may also be needed in your PATH.
 * <p>
 * (memo: this class does not hold "dataCenter" beacuse it is not needed for seed files that already exist.)
 *
 * @since 2021/09/14
 * @author otsuru
 */
class EventDataPreparer {

    /**
     * [s] delta for SAC files. SAC files with different delta will be interpolated
     * or downsampled.
     */
    private static final double DELTA = 0.05;
    /**
     * Maximum number of redirects to follow in downloads that require authentication.
     */
    private static final int MAX_REDIRECTS = 5;
    /**
     * Whether a warning has already been shown for downloading without authentication.
     */
    private static boolean noTokenWarned = false;

    /**
     * The event folder to download in
     */
    private final EventFolder eventDir;
    private final Path mseedSetPath;
    private final Path seedSetPath;
    private final Path sacSetPath;
    private final Path stationSetPath;
    private final Path respSetPath;

    private final GlobalCMTAccess eventData;

    /**
     * The event folder and its GCMT ID is set.
     * @param eventFolder (EventFolder) The event folder.
     * Input files must be in this folder if there are any. Output files will also be placed in this folder.
     */
    EventDataPreparer(EventFolder eventFolder) {
        eventDir = eventFolder;
        mseedSetPath = eventDir.toPath().resolve("mseed");
        seedSetPath = eventDir.toPath().resolve("seed");
        sacSetPath = eventDir.toPath().resolve("sac");
        stationSetPath = eventDir.toPath().resolve("station");
        respSetPath = eventDir.toPath().resolve("resp");
        eventData = eventFolder.getGlobalCMTID().getEventData();
    }

    /**
     * Downloads Mseed file from FDSNWS using specified parameters.
     * @param dataCenter (String) The name of the data center to download from.
     * @param networks (String) Network names for request, listed using commas. Wildcards (*, ?) allowed. Virtual networks are unsupported.
     * @param channels (String) Channels to be requested, listed using commas. Wildcards (*, ?) allowed.
     * @param headAdjustment (int) [min] The starting time of request with respect to event time.
     * @param footAdjustment (int) [min] The ending time of request with respect to event time.
     * @return (int) Status of download (-1: no attempts; 0: attempted but did not exist; 1: download success; 99: download failed).
     * @throws IOException
     */
    int downloadMseeds(String dataCenter, String networks, String channels, int headAdjustment, int footAdjustment)
            throws IOException {

        LocalDateTime cmtTime = eventData.getCMTTime();
        LocalDateTime startTime = cmtTime.plus(headAdjustment, ChronoUnit.MINUTES);
        LocalDateTime endTime = cmtTime.plus(footAdjustment, ChronoUnit.MINUTES);

        Files.createDirectories(mseedSetPath);

        // get list of data centers to collect data from
        List<DataCenterEnum> dataCenterList = DataCenterEnum.listForMseed(dataCenter);

        // download from each data center in list
        int downloadStatus = -1;
        for (DataCenterEnum dataCenterCode : dataCenterList) {
            Path mseedPath = mseedSetPath.resolve(eventData + "." + dataCenterCode + ".mseed");
            Path infPath = mseedSetPath.resolve(eventData + "." + dataCenterCode + ".inf");

            if (Files.exists(mseedPath) || Files.exists(infPath)) continue;

            try {
                if (downloadStatus < 0) downloadStatus = 0;
                if (downloadMseedEach(dataCenterCode, networks, channels, startTime, endTime, mseedPath, infPath)) {
                    // if any file was downloaded, status will be 1
                    if (downloadStatus < 1) downloadStatus = 1;
                }
            } catch (EarthScopeAuthenticationException e) {
                // authentication failures will not be solved by moving on, so do not suppress them
                throw e;
            } catch (IOException e) {
                // if any of the downloads failed, status will be 99
                // suppress exceptions for files that failed, and move on to the next file
                downloadStatus = 99;
            }
        }

        // return download status
        return downloadStatus;
    }

    private boolean downloadMseedEach(DataCenterEnum dataCenterCode, String networks, String channels,
            LocalDateTime startTime, LocalDateTime endTime, Path mseedPath, Path infPath) throws IOException {

        String urlString = dataCenterCode.getDataSelectUrl() + "net=" + networks + "&sta=*&loc=*&cha=" + channels +
                "&starttime=" + toLine(startTime) + "&endtime=" + toLine(endTime) + "&format=miniseed&nodata=404";
        URL url = new URL(urlString);

        // leave this for redirect validation
        //followingRedirects(url);

        System.err.print(" ~ Downloading mseed file from " + dataCenterCode + "...");
        try (InputStream inputStream = dataCenterCode.requiresAuthentication() ? openStreamWithAuthentication(url) : url.openStream()) {
            double sizeMiB = (double) Files.copy(inputStream, mseedPath, StandardCopyOption.REPLACE_EXISTING) / 1024 / 1024;
            System.err.println("\r ~ Downloaded from " + dataCenterCode + " : " + MathAid.roundToString(sizeMiB, 3) + " MiB  "
                    + DateTimeFormatter.ofPattern("<yyyy/MM/dd HH:mm:ss>").format(LocalDateTime.now()));
            return true;

        } catch (FileNotFoundException e) {
            // if there is no available data for this request, return false
            System.err.println("\r ! Data not found on " + dataCenterCode + ", skipping.");

            List<String> lines = List.of("Data not found on " + dataCenterCode);
            Files.write(infPath, lines, StandardCharsets.UTF_8, StandardOpenOption.CREATE);
            return false;

        } catch (EarthScopeAuthenticationException e) {
            // print message (without stack trace) and rethrow
            System.err.println("\r!!! Authentication with " + dataCenterCode + " failed: " + e.getMessage());

            Files.deleteIfExists(mseedPath);

            throw e;

        } catch (IOException e) {
            // print exceptions and rethrow
            System.err.println("\r!!! Download from " + dataCenterCode + " failed, skipping.");
            e.printStackTrace();

            Files.deleteIfExists(mseedPath);

            throw e;
        }
    }

    /**
     * Opens a stream for downloading data from a data center that requires authentication (i.e., EarthScope).
     * The access token is attached only to HTTPS URLs of EarthScope, including those reached by redirects.
     * When the access token is rejected (HTTP 401), it is refreshed and the request is retried once.
     * If the refresh token is not set, the request is made without authentication.
     * @param url (URL) URL of the request.
     * @return (InputStream) Stream of the response body.
     * @throws FileNotFoundException if there is no available data (HTTP 204, 404).
     * @throws EarthScopeAuthenticationException if authentication with EarthScope fails.
     * @throws IOException if the request fails due to other reasons.
     *
     * @since 2026/10/19
     * @author AI by otsuru
     */
    private static InputStream openStreamWithAuthentication(URL url) throws IOException {
        boolean useToken = EarthScopeTokenManager.isConfigured();
        if (!useToken && !noTokenWarned) {
            System.err.println("\r ! Environment variable " + EarthScopeTokenManager.REFRESH_TOKEN_ENV
                    + " is not set; downloading without authentication.");
            noTokenWarned = true;
        }

        HttpURLConnection connection = connectFollowingRedirects(url, useToken ? EarthScopeTokenManager.getAccessToken() : null);
        // if the access token is rejected, refresh it and retry once
        if (useToken && isRejectedByEarthScope(connection)) {
            connection.disconnect();
            EarthScopeTokenManager.invalidate();
            connection = connectFollowingRedirects(url, EarthScopeTokenManager.getAccessToken());
        }

        int code = connection.getResponseCode();
        String host = connection.getURL().getHost();
        if (isRejectedByEarthScope(connection)) {
            connection.disconnect();
            if (useToken) throw new EarthScopeAuthenticationException("EarthScope rejected the access token (HTTP 401).");
            else throw new EarthScopeAuthenticationException("EarthScope requires authentication (HTTP 401). Set environment variable "
                    + EarthScopeTokenManager.REFRESH_TOKEN_ENV + ".");
        }

        switch (code) {
        case HttpURLConnection.HTTP_OK:
            // do not save error pages (such as login pages) as data
            String contentType = connection.getContentType();
            if (contentType != null && contentType.toLowerCase(Locale.ROOT).startsWith("text/html")) {
                connection.disconnect();
                throw new IOException("Unexpected HTML response from " + host + ".");
            }
            return connection.getInputStream();
        case HttpURLConnection.HTTP_NO_CONTENT:
        case HttpURLConnection.HTTP_NOT_FOUND:
            connection.disconnect();
            throw new FileNotFoundException("No data available (HTTP " + code + ").");
        case HttpURLConnection.HTTP_FORBIDDEN:
            connection.disconnect();
            throw new IOException("Access denied by " + host + " (HTTP 403). The account may not have permission for the requested data.");
        default:
            connection.disconnect();
            throw new IOException(host + " returned HTTP " + code + ".");
        }
    }

    /**
     * Sends a GET request, following redirects only to HTTPS URLs.
     * The access token is attached only to URLs allowed by {@link EarthScopeTokenManager#isTokenRecipient(URL)}.
     * @param start (URL) URL of the request.
     * @param accessToken (String) Access token to attach. If null, no token is attached.
     * @return (HttpURLConnection) Connection of which the response is not a redirect.
     * @throws IOException if the request fails, or if redirected to a non-HTTPS URL.
     *
     * @since 2026/10/19
     * @author AI by otsuru
     */
    private static HttpURLConnection connectFollowingRedirects(URL start, String accessToken) throws IOException {
        URL url = start;
        for (int i = 0; i <= MAX_REDIRECTS; i++) {
            if (!"https".equalsIgnoreCase(url.getProtocol())) throw new IOException("Refused to access non-HTTPS URL at " + url.getHost() + ".");

            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            connection.setInstanceFollowRedirects(false);
            if (accessToken != null && EarthScopeTokenManager.isTokenRecipient(url)) {
                connection.setRequestProperty("Authorization", "Bearer " + accessToken);
            }

            int code = connection.getResponseCode();
            if (code / 100 != 3) return connection;

            String location = connection.getHeaderField("Location");
            connection.disconnect();
            if (location == null) throw new IOException("Redirect without location (HTTP " + code + ").");
            url = new URL(url, location);
        }
        throw new IOException("Too many redirects.");
    }

    /**
     * Checks whether the response is HTTP 401 from EarthScope, which means that the access token was rejected or is required.
     * HTTP 401 from other hosts is not counted, since no access token is sent to them.
     * @param connection (HttpURLConnection) Connection to check.
     * @return (boolean) Whether the response is HTTP 401 from EarthScope.
     * @throws IOException
     *
     * @since 2026/10/19
     * @author AI by otsuru
     */
    private static boolean isRejectedByEarthScope(HttpURLConnection connection) throws IOException {
        return connection.getResponseCode() == HttpURLConnection.HTTP_UNAUTHORIZED
                && EarthScopeTokenManager.isTokenRecipient(connection.getURL());
    }

    /**
     * Turns a date and time into a format accepted by FDSNWS.
     * @param time (LocalDateTime) Date and time to format.
     * @return (String) Date and time in the format accepted by FDSNWS.
     */
    private String toLine(LocalDateTime time) {
        return time.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
    }

    /**
     * Opens all mseed files under "mseed" using mseed2sac.
     * @return (boolean) true if success; false if no mseed files are found.
     * @throws IOException if mseed2sac failed.
     */
    boolean openMseeds() throws IOException {
        boolean flag = false;

        if (Files.exists(mseedSetPath)) {

            // SAC files that are left here may have been broken during configuration, so delete them
            try (DirectoryStream<Path> sacPaths = Files.newDirectoryStream(mseedSetPath, "*.SAC")) {
                for (Path sacPath : sacPaths) {
                    Files.delete(sacPath);
                }
            }

            // open all mseeds
            try (DirectoryStream<Path> mseedPaths = Files.newDirectoryStream(mseedSetPath, "*.mseed")) {
                for (Path mseedPath : mseedPaths) {
                    flag = true;
                    System.err.println(" ~ Opening " + mseedPath + " ...");
                    // expand mseed file
                    if (!mseed2sac(mseedPath.getFileName().toString())) {
                        throw new IOException("mseed2sac for " + mseedPath + " failed.");
                    }
                }
            }
        }

        return flag;
    }

    /**
     * Runs mseed2sac to extract SAC files from mseed: "mseed2sac [mseedfile]".
     * The mseed file must be placed under "eventDir/mseed".
     * @param mseedFileName (String) Name of mseedFile.
     * @return (boolean) Whether mseed2sac succeeded.
     * @throws IOException
     */
    private boolean mseed2sac(String mseedFileName) throws IOException {
        String command = "mseed2sac -O " + mseedFileName;
        ExternalProcess xProcess = ExternalProcess.launch(command, mseedSetPath);
        return xProcess.waitFor() == 0;
    }

    /**
     * Opens all seed files under "seed" using rdseed.
     * @return (boolean) true if success; false if no seed files are found.
     * @throws IOException if rdseed failed.
     */
    boolean openSeeds() throws IOException {
        boolean flag = false;

        if (Files.exists(seedSetPath)) {

            // SAC files that are left here may have been broken during configuration, so delete them
            try (DirectoryStream<Path> sacPaths = Files.newDirectoryStream(seedSetPath, "*.SAC")) {
                for (Path sacPath : sacPaths) {
                    Files.delete(sacPath);
                }
            }

            // open all seeds
            try (DirectoryStream<Path> seedPaths = Files.newDirectoryStream(seedSetPath, "*.seed")) {
                for (Path seedPath : seedPaths) {
                    flag = true;
                    System.err.println(" ~ Opening " + seedPath + " ...");
                    // expand seed file
                    if (!rdseed(seedPath.getFileName().toString())) {
                        throw new IOException("rdseed for " + seedPath + " failed.");
                    }
                }
            }
        }

        return flag;
    }

    /**
     * Runs rdseed to extract SAC files and RESP files from full seed: "rdseed -fRd [seedfile]".
     * The seed file must be placed under "eventDir/seed".
     * @param seedFileName (String) Name of seedFile.
     * @return (boolean) Whether rdseed succeeded.
     * @throws IOException
     */
    private boolean rdseed(String seedFileName) throws IOException {
        String command = "rdseed -fRd " + seedFileName;
        ExternalProcess xProcess = ExternalProcess.launch(command, seedSetPath);
        return xProcess.waitFor() == 0;
    }

    /**
     * Runs xml2resp to create RESP file from xml file: "xml2resp -o [outputfile] [inputfile]".
     * @param xmlFile (StationXmlFile) Name of input XML file.
     * @param respFile (RespDataFile) Name of output RESP file.
     * @return (boolean) Whether xml2resp succeeded.
     * @throws IOException
     */
    private boolean xml2resp(StationXmlFile xmlFile, RespDataFile respFile) throws IOException {
        String command = "xml2resp -o " + respSetPath.getFileName().resolve(respFile.getRespName())
                + " " + stationSetPath.getFileName().resolve(xmlFile.getXmlFileName());
        //System.err.println(command);
        ExternalProcess xProcess = ExternalProcess.launch(command, eventDir.toPath());
        return xProcess.waitFor() == 0;
    }

    /**
     * Downloads Station files and Resp files for the event, each in "station" and "resp", given a set of SAC files.
     * Station and event information will be written into the SAC header. Then, the SAC file will be interpolated.
     * The downloads may be skipped if the SAC file name is not in mseed-style.
     * @throws IOException
     */
/*    public void downloadMetadataMseed() throws IOException {
        Files.createDirectories(stationSetPath);
        Files.createDirectories(respSetPath);

        try (DirectoryStream<Path> sacPaths = Files.newDirectoryStream(eventDir.toPath(), "*.SAC")) {
            for (Path sacPath : sacPaths) {

                // set information based on SAC File name
                SacFileName sacFile = new SacFileName(sacPath.getFileName().toString(), "mseed");
                String network = sacFile.getNetwork();
                String station = sacFile.getStation();
                String location = sacFile.getLocation();
                String channel = sacFile.getChannel();

                RespDataFile respData = new RespDataFile(network, station, location, channel);
                respData.setRequest(startTime);
                respData.downloadRespData(respSetPath);

                StationInformationFile stationInfo = new StationInformationFile(network, station, location, channel, stationSetPath);
                stationInfo.setRequest(startTime, endTime);
                stationInfo.downloadStationInformation();
                stationInfo.readStationInformation();

                // read SAC file
                Map<SACHeaderEnum, String> headerMap = SACUtil.readHeader(sacPath);
                double[] sacdata = SACUtil.readSACData(sacPath);

                // set observer info
                // Files with empty locations may have khole "-12345", so it is set to "".
                if (location.isEmpty()) {
                    headerMap.put(SACHeaderEnum.KHOLE, "");
                }
                headerMap.put(SACHeaderEnum.STLA, stationInfo.getLatitude());
                headerMap.put(SACHeaderEnum.STLO, stationInfo.getLongitude());
                // CAUTION: up is dip=-90 but CMPINC=0, horizontal is dip=0 but CMPINC=90
                double inclination = Double.parseDouble(stationInfo.getDip()) + 90.0;
                headerMap.put(SACHeaderEnum.CMPINC, String.valueOf(inclination));
                headerMap.put(SACHeaderEnum.CMPAZ, stationInfo.getAzimuth());

                // set event info
                FullPosition sourcePosition = eventData.getCmtLocation();
                headerMap.put(SACHeaderEnum.KEVNM, eventData.toString());
                headerMap.put(SACHeaderEnum.EVLA, String.valueOf(sourcePosition.getLatitude()));
                headerMap.put(SACHeaderEnum.EVLO, String.valueOf(sourcePosition.getLongitude()));
                headerMap.put(SACHeaderEnum.EVDP, String.valueOf(6371 - sourcePosition.getR()));

                // set SAC settings
                // overwrite permission
                headerMap.put(SACHeaderEnum.LOVROK, String.valueOf(true));
                // calculate DIST, GCARC, AZ, and BAZ automatically   TODO: calculate manually
                headerMap.put(SACHeaderEnum.LCALDA, String.valueOf(true));

                // overwrite SAC file
                SACUtil.writeSAC(sacPath, headerMap, sacdata);

                // interpolate delta, and also stimulate automatic calculations of DIST, GCARC, AZ, and BAZ
                fixDelta(sacPath);
            }
        }
    }
*/
    /**
     * Downloads StationXML files for the event into "eventDir/station/", given a set of SAC files.
     * The downloads might be skipped if the SAC file name is not in mseed-style.
     * @param dataCenter (String) The name of the data center to download from.
     * @param redo (boolean) Whether to download existing stationXml files again.
     * @return (boolean) Whether all downloads succeeded (false if any of the downloads failed).
     * @throws IOException
     */
    boolean downloadXmlMseed(String dataCenter, boolean redo) throws IOException {
        if (!Files.exists(mseedSetPath)) {
            return true;
        }

        String urlHeader = DataCenterEnum.forStationXML(dataCenter).getStationUrl();

        Files.createDirectories(stationSetPath);
        System.err.println(" ~ Downloading XML files ...");

        boolean flag = true;
        try (DirectoryStream<Path> sacPaths = Files.newDirectoryStream(mseedSetPath, "*.SAC")) {
            for (Path sacPath : sacPaths) {

                // set information based on SAC File name
                SacFileName sacFile = new SacFileName(sacPath.getFileName().toString(), "mseed");
                String network = sacFile.getNetwork();
                String station = sacFile.getStation();
                String location = sacFile.getLocation();
                String channel = sacFile.getChannel();

                StationXmlFile stationInfo = new StationXmlFile(network, station, location, channel, stationSetPath);
                if ((!Files.exists(stationInfo.getXmlPath()) || redo) && !Files.exists(stationInfo.getInfPath())) {
                    // Here, "plusSeconds(1)" is to avoid error on ORFEUS Federator.
                    stationInfo.setRequest(urlHeader, eventData.getCMTTime(), eventData.getCMTTime().plusSeconds(1));
                    if (!stationInfo.downloadStationXml()) {
                        flag = false;
                    }
                }
            }
        }
        return flag;
    }

    /**
     * Constructs SAC and RESP files for an event, given a set of SAC files derived from an mseed.
     * RESP files will be created by xml2resp.
     * Information of the station and event will be written into the SAC header.
     * Then, the SAC file will be interpolated.
     * The procedures may be skipped if the SAC file name is not in mseed-style.
     * @throws IOException
     */
    void configureFilesMseed() throws IOException {
        if (!Files.exists(mseedSetPath)) {
            return;
        }

        Files.createDirectories(respSetPath);
        Files.createDirectories(sacSetPath);

        try (DirectoryStream<Path> sacPaths = Files.newDirectoryStream(mseedSetPath, "*.SAC")) {
            for (Path sacPath : sacPaths) {

                // set information based on SAC File name
                SacFileName sacFile = new SacFileName(sacPath.getFileName().toString(), "mseed");
                String network = sacFile.getNetwork();
                String station = sacFile.getStation();
                String location = sacFile.getLocation();
                String channel = sacFile.getChannel();

                // read stationXML file
                StationXmlFile stationInfo = new StationXmlFile(network, station, location, channel, stationSetPath);
                if (Files.exists(stationInfo.getInfPath())) {
                    // if we know the stationXML file does not exist, skip without exception log
                    continue;
                }
                if (!stationInfo.readStationXml()) {
                    // if the read fails, skip the SAC file
                    // Exception log is written inside the method.
                    // This is not counted in final report of DataAligner because there is usually nothing we can do about it.
                    continue;
                }

                // create resp file
                RespDataFile respFile = new RespDataFile(network, station, location, channel);
                if (!xml2resp(stationInfo, respFile)) {
                    // if RESP file fails to be created, skip the SAC file
                    System.err.println("!!! xml2resp for " + sacPath + " failed.");
                    continue;
                }

                // read SAC file
                Map<SACHeaderEnum, String> headerMap = SACUtil.readHeader(sacPath);
                double[] sacdata = SACUtil.readSACData(sacPath);
                int i1 = Integer.parseInt(headerMap.get(SACHeaderEnum.NZYEAR));
                int i2 = Integer.parseInt(headerMap.get(SACHeaderEnum.NZJDAY));
                int i3 = Integer.parseInt(headerMap.get(SACHeaderEnum.NZHOUR));
                int i4 = Integer.parseInt(headerMap.get(SACHeaderEnum.NZMIN));
                int i5 = Integer.parseInt(headerMap.get(SACHeaderEnum.NZSEC));
                int i6 = Integer.parseInt(headerMap.get(SACHeaderEnum.NZMSEC));

                // set observer info
                // Files with empty locations may have khole "-12345", so it is set to "".
                if (location.isEmpty()) {
                    headerMap.put(SACHeaderEnum.KHOLE, "");
                }
                headerMap.put(SACHeaderEnum.STLA, stationInfo.getLatitude());
                headerMap.put(SACHeaderEnum.STLO, stationInfo.getLongitude());
                // CAUTION: up is dip=-90 but CMPINC=0, horizontal is dip=0 but CMPINC=90
                double inclination = Double.parseDouble(stationInfo.getDip()) + 90.0;
                headerMap.put(SACHeaderEnum.CMPINC, String.valueOf(inclination));
                headerMap.put(SACHeaderEnum.CMPAZ, stationInfo.getAzimuth());

                // set event info
                FullPosition sourcePosition = eventData.getCmtPosition();
                headerMap.put(SACHeaderEnum.KEVNM, eventData.toString());
                headerMap.put(SACHeaderEnum.EVLA, String.valueOf(sourcePosition.getLatitude()));
                headerMap.put(SACHeaderEnum.EVLO, String.valueOf(sourcePosition.getLongitude()));
                headerMap.put(SACHeaderEnum.EVDP, String.valueOf(6371 - sourcePosition.getR()));

                // set SAC settings
                // overwrite permission
                headerMap.put(SACHeaderEnum.LOVROK, String.valueOf(true));
                // calculate DIST, GCARC, AZ, and BAZ automatically   TODO: calculate manually
                headerMap.put(SACHeaderEnum.LCALDA, String.valueOf(true));

                // overwrite SAC file
                SACUtil.writeSAC(sacPath, headerMap, sacdata);

                // interpolate delta, and also stimulate automatic calculations of DIST, GCARC, AZ, and BAZ
                fixDelta(sacPath);

                // move completed SAC file to "sac"
                Files.move(sacPath, sacSetPath.resolve(sacFile.getFormattedFileName(i1, i2, i3, i4, i5, i6)),
                        StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /**
     * Treats SAC and RESP files produced by rdseed.
     * RESP files are moved to "resp".
     * SAC files will have event information written into the header, and will then be interpolated.
     * The procedures may be skipped if the SAC file name is not in seed-style.
     * @throws IOException
     */
    void organizeFilesSeed() throws IOException {
        if (!Files.exists(seedSetPath)) {
            return;
        }

        Files.createDirectories(respSetPath);
        Files.createDirectories(sacSetPath);

        try (DirectoryStream<Path> sacPaths = Files.newDirectoryStream(seedSetPath, "*.SAC")) {
            for (Path sacPath : sacPaths) {

                // set information based on SAC File name
                SacFileName sacFile = new SacFileName(sacPath.getFileName().toString(), "seed");
                String network = sacFile.getNetwork();
                String station = sacFile.getStation();
                String location = sacFile.getLocation();
                String channel = sacFile.getChannel();

                // move resp file
                String respFileName = new RespDataFile(network, station, location, channel).getRespName();
                // There are cases where 2 SAC files exist for 1 channel, in which case there is only 1 resp file.
                //   The resp file will be moved when treating the 1st SAC file, so nothing has to be moved for the 2nd SAC file.
                if (Files.exists(seedSetPath.resolve(respFileName))) {
                    Files.move(seedSetPath.resolve(respFileName), respSetPath.resolve(respFileName),
                            StandardCopyOption.REPLACE_EXISTING);
                }

                // read SAC file
                Map<SACHeaderEnum, String> headerMap = SACUtil.readHeader(sacPath);
                double[] sacdata = SACUtil.readSACData(sacPath);
                int i1 = Integer.parseInt(headerMap.get(SACHeaderEnum.NZYEAR));
                int i2 = Integer.parseInt(headerMap.get(SACHeaderEnum.NZJDAY));
                int i3 = Integer.parseInt(headerMap.get(SACHeaderEnum.NZHOUR));
                int i4 = Integer.parseInt(headerMap.get(SACHeaderEnum.NZMIN));
                int i5 = Integer.parseInt(headerMap.get(SACHeaderEnum.NZSEC));
                int i6 = Integer.parseInt(headerMap.get(SACHeaderEnum.NZMSEC));

                // set observer info
                // Files with empty locations may have khole "-12345", so it is set to "".
                if (location.isEmpty()) {
                    headerMap.put(SACHeaderEnum.KHOLE, "");
                }
                // other observer info should be filled

                // set event info
                FullPosition sourcePosition = eventData.getCmtPosition();
                headerMap.put(SACHeaderEnum.KEVNM, eventData.toString());
                headerMap.put(SACHeaderEnum.EVLA, String.valueOf(sourcePosition.getLatitude()));
                headerMap.put(SACHeaderEnum.EVLO, String.valueOf(sourcePosition.getLongitude()));
                headerMap.put(SACHeaderEnum.EVDP, String.valueOf(6371 - sourcePosition.getR()));

                // set SAC settings
                // overwrite permission
                headerMap.put(SACHeaderEnum.LOVROK, String.valueOf(true));
                // calculate DIST, GCARC, AZ, and BAZ automatically   TODO: calculate manually
                headerMap.put(SACHeaderEnum.LCALDA, String.valueOf(true));

                // overwrite SAC file
                SACUtil.writeSAC(sacPath, headerMap, sacdata);

                // interpolate delta, and also stimulate automatic calculations of DIST, GCARC, AZ, and BAZ
                fixDelta(sacPath);

                // move completed SAC file to "sac"
                Files.move(sacPath, sacSetPath.resolve(sacFile.getFormattedFileName(i1, i2, i3, i4, i5, i6)),
                        StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /** TODO: this need not be here if we can calculate manually.
     * Interpolates SAC file with DELTA (which is currently 0.05 sec thus 20 Hz).
     * Automatic calculations of DIST, GCARC, AZ, and BAZ will be stimulated here.
     * @param sacPath (Path) Path of SAC file to be treated.
     * @throws IOException
     */
    private void fixDelta(Path sacPath) throws IOException {

        try (SAC sacD = SAC.createProcess()) {
            String cwd = sacPath.getParent().toString();

            // set current directory
            sacD.inputCMD("cd " + cwd);
            // read
            sacD.inputCMD("r " + sacPath.getFileName());

            sacD.inputCMD("interpolate delta " + DELTA);
            sacD.inputCMD("w over");
        }
    }

    /**
     * Follow redirects while HTTP Status Codes are 3xx.
     * Leave this method for redirect validation.
     * @param start (URL)
     * @return HttpURLConnection when HTTP Status Codes are NOT 3xx
     * @throws IOException
     */
    static HttpURLConnection followingRedirects(URL start) throws IOException {
        URL url = start;

        for (int i = 0; i < 10; i++) {
            HttpURLConnection con = (HttpURLConnection) url.openConnection();
            con.setInstanceFollowRedirects(false);
            con.setConnectTimeout(30_000);
            con.setReadTimeout(30_000);
            con.setRequestMethod("GET");
            con.setRequestProperty("User-Agent", "Mozilla/5.0");
            con.setRequestProperty("Accept", "*/*");

            int code = con.getResponseCode();
            String loc = con.getHeaderField("Location");

            System.err.printf(
                    "Step %d: %s -> %d %s | Location=%s | CT=%s | CL=%d%n",
                    i, url, code, con.getResponseMessage(),
                    loc, con.getContentType(), con.getContentLengthLong());

            if (code / 100 == 3 && loc != null) {
                url = new URL(url, loc);
                continue;
            }
            return con;
        }
        throw new IOException("Too many redirects");
    }

}