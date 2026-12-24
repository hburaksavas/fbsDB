// The database tools, in the order of the dialog's list and the Database menu.
export const databaseTools=[
  {id:'sessions',label:'Sessions and locks',help:'Reads GV$SESSION and GV$LOCKED_OBJECT.'},
  {id:'topSql',label:'Top SQL',help:'Reads V$SQLAREA, the statements still in the shared pool.'},
  {id:'invalid',label:'Invalid objects',help:'Compiling runs only after you confirm.'},
  {id:'search',label:'Search the database',help:'Searches the data dictionary, not the rows of your tables.'},
  {id:'jobs',label:'Scheduler jobs',help:'Job actions open as SQL; nothing is started from here.'},
  {id:'storage',label:'Storage and statistics',help:'Row counts are the optimizer\'s statistics, not a count.'},
  {id:'compare',label:'Compare schemas',help:'The script is a draft; dropping statements are commented out.'},
  {id:'diagram',label:'Schema diagram',help:'Drawn from the foreign keys in the data dictionary.'},
  {id:'ddl',label:'Write DDL files',help:'Always writes to a new folder.'}
];
