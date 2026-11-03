package com.example.ft_file_manager

object TransferManager {
    var filesToMove: List<FileModel> = emptyList()
    var isCut: Boolean = false

    // Πηγές
    var sourceIsSmb: Boolean = false
    var sourceIsSftp: Boolean = false
    var sourceIsFtp: Boolean = false

    // Στοιχεία σύνδεσης SMB
    var smbHost: String = ""
    var smbUser: String = ""
    var smbPass: String = ""

    // Στοιχεία σύνδεσης SFTP
    var sftpHost: String = ""
    var sftpUser: String = ""
    var sftpPass: String = ""
    var sftpPort: Int = 22

    // Στοιχεία σύνδεσης FTP
    var ftpHost: String = ""
    var ftpUser: String = ""
    var ftpPass: String = ""

    // Συνάρτηση καθαρισμού
    fun clear() {
        filesToMove = emptyList()
        isCut = false
        sourceIsSmb = false
        sourceIsSftp = false
        sourceIsFtp = false
        smbHost = ""
        smbUser = ""
        smbPass = ""
        sftpHost = ""
        sftpUser = ""
        sftpPass = ""
        ftpHost = ""
        ftpUser = ""
        ftpPass = ""
    }
}